package com.sachingupta.contactnexus.messaging;

import com.sachingupta.contactnexus.contact.Contact;
import com.sachingupta.contactnexus.contact.Interaction;
import com.sachingupta.contactnexus.contact.Tag;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Domain events for ContactNexus-AI, written to the {@code outbox} table in the
 * caller's transaction (transactional outbox; Debezium publishes them).
 *
 * <p>Events are collected per transaction and written just before it commits,
 * one per entity: several calls for the same contact (an update inside a merge,
 * then the merge's own changes) become one event carrying the final state, and a
 * delete wins over earlier saves. A rolled-back transaction writes nothing.
 *
 * <p>Event types (routing keys) and payloads:
 * <ul>
 *   <li>{@code contact.created}, {@code contact.updated}: the contact's state
 *       ({@link #snapshot}), tags included, photo excluded</li>
 *   <li>{@code contact.deleted}: {@code contactId, ownerId}, plus {@code mergedInto}
 *       when it was merged into another contact (its timeline moved there)</li>
 *   <li>{@code contact.owner_deleted}: {@code ownerId}; the account and all its
 *       contacts and interactions are gone</li>
 *   <li>{@code interaction.logged}: the interaction; {@code interaction.deleted}:
 *       {@code interactionId, contactId, ownerId}</li>
 * </ul>
 * Deleting a contact also deletes its interactions; no separate events are sent.
 */
@Component
@RequiredArgsConstructor
public class Outbox {

    private static final String INSERT = """
            INSERT INTO outbox (id, aggregate_type, aggregate_id, type, payload, created_at)
            VALUES (?, ?, ?, ?, ?::jsonb, clock_timestamp())""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final OutboxProperties props;
    private final DebeziumWaker waker;
    private final EntityManager entityManager;

    public void contactCreated(Contact contact) {
        put("contact", contact.getId(), "contact.created", () -> snapshot(contact), false);
    }

    public void contactUpdated(Contact contact) {
        put("contact", contact.getId(), "contact.updated", () -> snapshot(contact), false);
    }

    public void contactDeleted(Long ownerId, Long contactId) {
        contactDeleted(ownerId, contactId, null);
    }

    /** {@code mergedInto}: the contact that absorbed this one, or null. */
    public void contactDeleted(Long ownerId, Long contactId, Long mergedInto) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("contactId", contactId);
        payload.put("ownerId", ownerId);
        if (mergedInto != null) payload.put("mergedInto", mergedInto);
        put("contact", contactId, "contact.deleted", () -> payload, true);
    }

    public void ownerDeleted(Long ownerId) {
        put("user", ownerId, "contact.owner_deleted", () -> Map.of("ownerId", ownerId), true);
    }

    public void interactionLogged(Interaction i) {
        put("interaction", i.getId(), "interaction.logged", () -> {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("interactionId", i.getId());
            p.put("contactId", i.getContactId());
            p.put("ownerId", i.getOwnerId());
            p.put("type", i.getType().name());
            p.put("note", i.getNote());
            p.put("occurredAt", i.getOccurredAt());
            return p;
        }, false);
    }

    public void interactionDeleted(Interaction i) {
        put("interaction", i.getId(), "interaction.deleted", () -> Map.of(
                "interactionId", i.getId(), "contactId", i.getContactId(), "ownerId", i.getOwnerId()), true);
    }

    /** The event body for contact.created / contact.updated. */
    static Map<String, Object> snapshot(Contact c) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("contactId", c.getId());
        p.put("ownerId", c.getOwnerId());
        p.put("firstName", c.getFirstName());
        p.put("lastName", c.getLastName());
        p.put("email", c.getEmail());
        p.put("phone", c.getPhone());
        p.put("bio", c.getBio());
        p.put("notes", c.getNotes());
        p.put("street", c.getStreet());
        p.put("city", c.getCity());
        p.put("state", c.getState());
        p.put("country", c.getCountry());
        p.put("zipCode", c.getZipCode());
        p.put("githubUrl", c.getGithubUrl());
        p.put("linkedinUrl", c.getLinkedinUrl());
        p.put("instagramUrl", c.getInstagramUrl());
        p.put("tags", c.getTags().stream().map(Tag::getName).sorted(String.CASE_INSENSITIVE_ORDER).toList());
        p.put("favorite", c.isFavorite());
        p.put("birthdayMonth", c.getBirthdayMonth());
        p.put("birthdayDay", c.getBirthdayDay());
        p.put("birthdayYear", c.getBirthdayYear());
        p.put("lastContactedAt", c.getLastContactedAt());
        return p;
    }

    // ------------------------------------------------------------------ buffer

    private record Pending(String aggregateType, Long aggregateId, String type,
                           Supplier<Map<String, Object>> payload, boolean delete) {
    }

    /** One per transaction; written in beforeCommit. */
    private final class Buffer implements TransactionSynchronization {
        final Map<String, Pending> events = new LinkedHashMap<>();

        Outbox owner() {
            return Outbox.this;
        }

        void add(Pending e) {
            String key = e.aggregateType() + ":" + e.aggregateId();
            // A delete replaces anything before it. A later save keeps the earlier
            // event (created stays created); its payload is read at commit, so it
            // carries the final state either way.
            if (e.delete() || !events.containsKey(key)) {
                events.put(key, e);
            }
        }

        @Override
        public void beforeCommit(boolean readOnly) {
            // Write pending entity changes first. Hibernate would otherwise run its
            // UPDATE at commit, after these inserts, so a writer waiting on another
            // transaction's row lock would already have taken its clock_timestamp()
            // and could carry an earlier occurredAt than the edit that committed
            // before it. Contact has no @Version, so this is what orders them.
            entityManager.flush();
            for (Pending e : events.values()) {
                write(e);
            }
        }

        @Override
        public void afterCommit() {
            if (!events.isEmpty()) waker.wake();
        }
    }

    private void put(String aggregateType, Long aggregateId, String type,
                     Supplier<Map<String, Object>> payload, boolean delete) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Outbox events must be recorded inside a transaction");
        }
        // Looked up among the current transaction's synchronizations (not bound as
        // a resource), so a suspended outer transaction keeps its own buffer.
        Buffer buffer = TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(Buffer.class::isInstance).map(Buffer.class::cast)
                .filter(b -> b.owner() == this)
                .findFirst()
                .orElseGet(() -> {
                    Buffer b = new Buffer();
                    TransactionSynchronizationManager.registerSynchronization(b);
                    return b;
                });
        buffer.add(new Pending(aggregateType, aggregateId, type, payload, delete));
    }

    private void write(Pending e) {
        UUID id = UUID.randomUUID();
        jdbc.update(INSERT, id, e.aggregateType(), String.valueOf(e.aggregateId()), e.type(),
                json.writeValueAsString(e.payload().get()));
        if (props.deleteAfterInsert()) {
            jdbc.update("DELETE FROM outbox WHERE id = ?", id);
        }
    }
}
