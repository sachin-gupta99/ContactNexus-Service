package com.sachingupta.contactnexus.messaging;

import com.sachingupta.contactnexus.IntegrationTest;
import com.sachingupta.contactnexus.contact.Contact;
import com.sachingupta.contactnexus.contact.ContactRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The AI service drops an event whose occurredAt (outbox.created_at) is not newer
 * than the last one it applied, so created_at has to follow commit order.
 */
class OutboxTimingIT extends IntegrationTest {

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ContactRepository contacts;

    @Autowired
    Outbox outbox;

    @Autowired
    JdbcTemplate jdbc;

    long contactId;

    @BeforeEach
    void createContact() throws Exception {
        TestUser owner = newUser();
        MvcResult r = mvc.perform(json(post("/api/v1/contacts"), "{\"firstName\":\"Tara\",\"email\":\"tara@x.com\"}")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isCreated()).andReturn();
        contactId = ((Number) read(r, "$.id")).longValue();
    }

    @Test
    void createdAtIsWriteTimeNotTransactionStart() {
        Instant start = tx.execute(s -> {
            Instant txStart = jdbc.queryForObject("SELECT now()", Timestamp.class).toInstant();
            sleep(150);
            Contact c = contacts.findById(contactId).orElseThrow();
            c.setNotes("t1");
            outbox.contactUpdated(c);
            return txStart;
        });

        Instant createdAt = jdbc.queryForObject("""
                SELECT max(created_at) FROM outbox
                WHERE aggregate_type = 'contact' AND aggregate_id = ? AND type = 'contact.updated'""",
                Timestamp.class, String.valueOf(contactId)).toInstant();
        assertThat(createdAt).isAfter(start.plusMillis(100));
    }

    @Test
    void concurrentEditsAreOrderedByCommit() throws Exception {
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch lockHeld = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // A starts first but commits second: by the time it commits, B holds the
            // row lock, so A's UPDATE waits for B's commit.
            Future<?> a = pool.submit(() -> tx.executeWithoutResult(s -> {
                Contact c = contacts.findById(contactId).orElseThrow();
                c.setNotes("A");
                outbox.contactUpdated(c);
                aStarted.countDown();
                await(lockHeld);
            }));
            // B starts second, takes the row lock, and commits first (after a pause
            // long enough for A to reach its commit).
            Future<?> b = pool.submit(() -> {
                await(aStarted);
                tx.executeWithoutResult(s -> {
                    Contact c = contacts.findById(contactId).orElseThrow();
                    c.setNotes("B");
                    contacts.saveAndFlush(c);
                    outbox.contactUpdated(c);
                    lockHeld.countDown();
                    sleep(500);
                });
            });
            b.get(10, TimeUnit.SECONDS);
            a.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        List<String> notesInEventOrder = jdbc.queryForList("""
                SELECT payload->>'notes' FROM outbox
                WHERE aggregate_type = 'contact' AND aggregate_id = ? AND type = 'contact.updated'
                ORDER BY created_at""", String.class, String.valueOf(contactId));
        assertThat(notesInEventOrder).containsExactly("B", "A");
        assertThat(contacts.findById(contactId).orElseThrow().getNotes()).isEqualTo("A");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("lock never taken");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
