package com.sachingupta.contactnexus.messaging;

import com.sachingupta.contactnexus.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V11 against real PostgreSQL: the shape Debezium's outbox router expects. */
class OutboxTableIT extends IntegrationTest {

    private static final String INSERT = """
            INSERT INTO outbox (id, aggregate_type, aggregate_id, type, payload)
            VALUES (?, ?, ?, ?, ?::jsonb)""";

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void storesAnEventWithJsonPayloadAndDefaultTimestamp() {
        UUID id = UUID.randomUUID();
        jdbc.update(INSERT, id, "contact", "42", "contact.created", "{\"contactId\":42,\"ownerId\":7}");

        var row = jdbc.queryForMap(
                "SELECT type, payload->>'ownerId' AS owner, created_at FROM outbox WHERE id = ?", id);
        assertThat(row.get("type")).isEqualTo("contact.created");
        assertThat(row.get("owner")).isEqualTo("7");
        assertThat(row.get("created_at")).isNotNull();
    }

    @Test
    void rejectsATypeThatIsNotADottedRoutingKey() {
        assertThatThrownBy(() -> jdbc.update(INSERT, UUID.randomUUID(), "contact", "42", "ContactCreated", "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsAPayloadThatIsNotJson() {
        assertThatThrownBy(() -> jdbc.update(INSERT, UUID.randomUUID(), "contact", "42", "contact.updated", "not json"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
