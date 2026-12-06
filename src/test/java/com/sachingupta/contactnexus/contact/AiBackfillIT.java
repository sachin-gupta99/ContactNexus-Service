package com.sachingupta.contactnexus.contact;

import com.sachingupta.contactnexus.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The AI backfill re-emits every contact and interaction through the outbox. */
@TestPropertySource(properties = "app.jobs.token=test-jobs-token")
class AiBackfillIT extends IntegrationTest {

    private static final String BACKFILL = "/api/v1/internal/jobs/ai-backfill";

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ContactRepository contacts;

    @Autowired
    InteractionRepository interactions;

    @Test
    void backfillEmitsOneEventPerContactAndInteraction() throws Exception {
        TestUser owner = newUser();
        long first = create(owner, "{\"firstName\":\"Ana\",\"email\":\"ana@x.com\"}");
        long second = create(owner, "{\"firstName\":\"Ben\",\"email\":\"ben@x.com\"}");
        MvcResult r = mvc.perform(json(post("/api/v1/contacts/" + first + "/interactions"),
                        "{\"type\":\"CALL\",\"note\":\"Catch-up\",\"occurredAt\":\"2026-01-10T09:00:00Z\"}")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isCreated()).andReturn();
        long interaction = ((Number) read(r, "$.id")).longValue();

        int firstBefore = count("contact", first, "contact.updated");
        int secondBefore = count("contact", second, "contact.updated");
        int interactionBefore = count("interaction", interaction, "interaction.logged");

        MvcResult result = mvc.perform(post(BACKFILL).with(freshIp()).header("X-Jobs-Token", "test-jobs-token"))
                .andExpect(status().isOk()).andReturn();

        long contacts = jdbc.queryForObject("SELECT count(*) FROM contacts", Long.class);
        long interactions = jdbc.queryForObject("SELECT count(*) FROM interactions", Long.class);
        assertThat(((Number) read(result, "$.contacts")).longValue()).isEqualTo(contacts);
        assertThat(((Number) read(result, "$.interactions")).longValue()).isEqualTo(interactions);
        assertThat(count("contact", first, "contact.updated")).isEqualTo(firstBefore + 1);
        assertThat(count("contact", second, "contact.updated")).isEqualTo(secondBefore + 1);
        assertThat(count("interaction", interaction, "interaction.logged")).isEqualTo(interactionBefore + 1);
    }

    /**
     * A backfill page must lock its rows until it commits. Otherwise an edit or
     * delete that commits while the page is open is followed by the page's older
     * snapshot with a later occurredAt, and the AI keeps (or resurrects) it.
     */
    @Test
    void backfillPagesLockTheirRowsUntilCommit() throws Exception {
        TestUser owner = newUser();
        long contact = create(owner, "{\"firstName\":\"Cy\",\"email\":\"cy@x.com\"}");
        MvcResult r = mvc.perform(json(post("/api/v1/contacts/" + contact + "/interactions"),
                        "{\"type\":\"CALL\",\"note\":\"Hi\",\"occurredAt\":\"2026-01-10T09:00:00Z\"}")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isCreated()).andReturn();
        long interaction = ((Number) read(r, "$.id")).longValue();

        tx.executeWithoutResult(s -> {
            assertThat(contacts.findTop200ByIdGreaterThanOrderByIdAsc(contact - 1)).isNotEmpty();
            assertThat(interactions.findTop200ByIdGreaterThanOrderByIdAsc(interaction - 1)).isNotEmpty();
            assertThatThrownBy(() -> writeFromAnotherTransaction("UPDATE contacts SET notes = 'x' WHERE id = ?", contact))
                    .hasMessageContaining("lock");
            assertThatThrownBy(() -> writeFromAnotherTransaction("DELETE FROM interactions WHERE id = ?", interaction))
                    .hasMessageContaining("lock");
        });
    }

    /** Runs a write on its own connection with a short lock_timeout; throws if it had to wait. */
    private void writeFromAnotherTransaction(String sql, long id) {
        try {
            CompletableFuture.runAsync(() -> tx.executeWithoutResult(s -> {
                jdbc.execute("SET LOCAL lock_timeout = '300ms'");
                jdbc.update(sql, id);
            })).join();
        } catch (java.util.concurrent.CompletionException e) {
            throw (RuntimeException) e.getCause();
        }
    }

    @Test
    void backfillRejectsWrongToken() throws Exception {
        mvc.perform(post(BACKFILL).with(freshIp()).header("X-Jobs-Token", "nope"))
                .andExpect(status().isForbidden());
    }

    private long create(TestUser owner, String body) throws Exception {
        MvcResult r = mvc.perform(json(post("/api/v1/contacts"), body).header("Authorization", owner.bearer()))
                .andExpect(status().isCreated()).andReturn();
        return ((Number) read(r, "$.id")).longValue();
    }

    private int count(String aggregateType, long id, String type) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM outbox WHERE aggregate_type = ? AND aggregate_id = ? AND type = ?",
                Integer.class, aggregateType, String.valueOf(id), type);
    }
}
