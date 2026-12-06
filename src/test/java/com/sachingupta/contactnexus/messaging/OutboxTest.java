package com.sachingupta.contactnexus.messaging;

import com.sachingupta.contactnexus.contact.Contact;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** The per-transaction buffer, driven by hand instead of a real transaction manager. */
class OutboxTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DebeziumWaker waker = mock(DebeziumWaker.class);
    private final EntityManager entityManager = mock(EntityManager.class);

    private Outbox outbox(boolean deleteAfterInsert) {
        return new Outbox(jdbc, JsonMapper.builder().build(),
                new OutboxProperties(deleteAfterInsert, "", Duration.ofMinutes(5)), waker, entityManager);
    }

    @BeforeEach
    void startTransaction() {
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void endTransaction() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    private static void commit() {
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(s -> s.beforeCommit(false));
        syncs.forEach(TransactionSynchronization::afterCommit);
    }

    private static Contact contact(long id) {
        Contact c = Contact.builder().ownerId(7L).firstName("Ravi").email("ravi@x.com").build();
        c.setId(id);
        return c;
    }

    /** The INSERT arguments: id, aggregate_type, aggregate_id, type, payload. */
    private List<Object[]> inserts() {
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, org.mockito.Mockito.atLeast(0)).update(startsWith("INSERT"), args.capture());
        return args.getAllValues();
    }

    @Test
    void beforeCommitFlushesEntityManagerBeforeWriting() {
        Outbox outbox = outbox(false);
        outbox.contactUpdated(contact(1));

        commit();

        // Hibernate would otherwise UPDATE the entity at commit, after the outbox
        // insert, so the insert's clock_timestamp() wouldn't wait for the row lock.
        InOrder order = inOrder(entityManager, jdbc);
        order.verify(entityManager).flush();
        order.verify(jdbc).update(startsWith("INSERT INTO outbox"), any(Object[].class));
    }

    @Test
    void nothingIsWrittenBeforeCommitAndARollbackWritesNothing() {
        Outbox outbox = outbox(true);
        outbox.contactCreated(contact(1));

        verifyNoInteractions(jdbc);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verifyNoInteractions(jdbc, waker);
    }

    @Test
    void createdThenUpdatedIsOneCreatedEventWithTheFinalState() {
        Outbox outbox = outbox(false);
        Contact c = contact(1);
        outbox.contactCreated(c);
        c.setFirstName("Ravi K");
        c.setFavorite(true);
        outbox.contactUpdated(c);

        commit();

        List<Object[]> inserts = inserts();
        assertThat(inserts).hasSize(1);
        assertThat(inserts.get(0)[1]).isEqualTo("contact");
        assertThat(inserts.get(0)[2]).isEqualTo("1");
        assertThat(inserts.get(0)[3]).isEqualTo("contact.created");
        assertThat((String) inserts.get(0)[4]).contains("\"firstName\":\"Ravi K\"", "\"favorite\":true", "\"tags\":[]");
        verify(waker).wake();
    }

    @Test
    void aDeleteReplacesEarlierSavesAndAnUpdateAfterItIsIgnored() {
        Outbox outbox = outbox(false);
        Contact c = contact(1);
        outbox.contactUpdated(c);
        outbox.contactDeleted(7L, 1L, 2L);
        outbox.contactUpdated(c);

        commit();

        List<Object[]> inserts = inserts();
        assertThat(inserts).hasSize(1);
        assertThat(inserts.get(0)[3]).isEqualTo("contact.deleted");
        assertThat((String) inserts.get(0)[4]).isEqualTo("{\"contactId\":1,\"ownerId\":7,\"mergedInto\":2}");
    }

    @Test
    void eachEntityGetsItsOwnEventInOrder() {
        Outbox outbox = outbox(false);
        outbox.contactUpdated(contact(1));
        outbox.contactDeleted(7L, 2L);
        outbox.ownerDeleted(7L);

        commit();

        assertThat(inserts()).extracting(a -> a[3])
                .containsExactly("contact.updated", "contact.deleted", "contact.owner_deleted");
    }

    @Test
    void deletesEachRowRightAfterInsertingIt() {
        Outbox outbox = outbox(true);
        outbox.contactCreated(contact(1));
        outbox.contactCreated(contact(2));

        commit();

        verify(jdbc, times(2)).update(startsWith("INSERT"), any(Object[].class));
        verify(jdbc, times(2)).update(eq("DELETE FROM outbox WHERE id = ?"), any(Object.class));
    }

    @Test
    void keepsRowsWhenConfiguredTo() {
        Outbox outbox = outbox(false);
        outbox.contactCreated(contact(1));

        commit();

        verify(jdbc, never()).update(eq("DELETE FROM outbox WHERE id = ?"), any(Object.class));
    }

    @Test
    void refusesToRecordOutsideATransaction() {
        TransactionSynchronizationManager.clearSynchronization();
        try {
            assertThatThrownBy(() -> outbox(true).contactCreated(contact(1)))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            TransactionSynchronizationManager.initSynchronization();
        }
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }
}
