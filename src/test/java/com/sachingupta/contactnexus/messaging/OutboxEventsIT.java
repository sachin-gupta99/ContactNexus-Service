package com.sachingupta.contactnexus.messaging;

import com.sachingupta.contactnexus.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every contact/interaction change writes its outbox event in the same transaction. */
class OutboxEventsIT extends IntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    TestUser owner;

    @BeforeEach
    void setUp() throws Exception {
        owner = newUser();
    }

    @Test
    void contactLifecycleEmitsCreatedUpdatedDeleted() throws Exception {
        long id = create("""
                {"firstName":"Ravi","email":"ravi@x.com","tags":["Work"],"notes":"Met at a conference"}""");
        Map<String, Object> created = only(events("contact", id));
        assertThat(created.get("type")).isEqualTo("contact.created");
        assertThat(created.get("email")).isEqualTo("ravi@x.com");
        assertThat(created.get("tags")).isEqualTo("[\"Work\"]");
        assertThat(created.get("owner")).isEqualTo(String.valueOf(owner.id()));

        mvc.perform(json(put("/api/v1/contacts/" + id), """
                        {"firstName":"Ravi K","email":"ravi@x.com","tags":["Work"]}""")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
        mvc.perform(json(put("/api/v1/contacts/" + id + "/favorite"), "{\"favorite\":true}")
                .header("Authorization", owner.bearer())).andExpect(status().isOk());
        mvc.perform(delete("/api/v1/contacts/" + id).header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent());

        assertThat(events("contact", id)).extracting(e -> e.get("type"))
                .containsExactly("contact.created", "contact.updated", "contact.updated", "contact.deleted");
        assertThat(events("contact", id).get(1).get("firstName")).isEqualTo("Ravi K");
        assertThat(events("contact", id).get(2).get("favorite")).isEqualTo("true");
    }

    @Test
    void interactionsEmitLoggedAndDeleted() throws Exception {
        long contact = create("{\"firstName\":\"Ana\",\"email\":\"ana@x.com\"}");
        MvcResult r = mvc.perform(json(post("/api/v1/contacts/" + contact + "/interactions"),
                        "{\"type\":\"MEETING\",\"note\":\"Coffee\",\"occurredAt\":\"2026-01-10T09:00:00Z\"}")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isCreated()).andReturn();
        long interaction = ((Number) read(r, "$.id")).longValue();

        Map<String, Object> logged = only(events("interaction", interaction));
        assertThat(logged.get("type")).isEqualTo("interaction.logged");
        assertThat(logged.get("contact")).isEqualTo(String.valueOf(contact));
        assertThat(logged.get("interactionType")).isEqualTo("MEETING");
        assertThat(logged.get("note")).isEqualTo("Coffee");
        assertThat(logged.get("occurredAt")).isEqualTo("2026-01-10T09:00:00Z");

        mvc.perform(delete("/api/v1/contacts/" + contact + "/interactions/" + interaction)
                .header("Authorization", owner.bearer())).andExpect(status().isNoContent());
        assertThat(events("interaction", interaction)).extracting(e -> e.get("type"))
                .containsExactly("interaction.logged", "interaction.deleted");
    }

    @Test
    void mergeEmitsOneUpdateWithTheFinalStateAndDeletesPointingAtTheKeptContact() throws Exception {
        long keep = create("{\"firstName\":\"Ravi\",\"email\":\"ravi@x.com\"}");
        long dup = create("{\"firstName\":\"Ravi\",\"email\":\"ravi.k@x.com\"}");
        mvc.perform(json(put("/api/v1/contacts/" + dup + "/favorite"), "{\"favorite\":true}")
                .header("Authorization", owner.bearer())).andExpect(status().isOk());
        int before = events("contact", keep).size();

        mvc.perform(json(post("/api/v1/contacts/merge"), """
                        {"keepId":%d,"mergeIds":[%d],"values":{"firstName":"Ravi","email":"ravi@x.com"}}"""
                        .formatted(keep, dup))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk());

        List<Map<String, Object>> fromMerge = events("contact", keep).subList(before, events("contact", keep).size());
        // update() inside the merge and the merge itself coalesce into one event,
        // written at commit: it shows the favourite the merge set after update().
        assertThat(fromMerge).hasSize(1);
        assertThat(fromMerge.get(0).get("type")).isEqualTo("contact.updated");
        assertThat(fromMerge.get(0).get("favorite")).isEqualTo("true");

        Map<String, Object> deleted = events("contact", dup).getLast();
        assertThat(deleted.get("type")).isEqualTo("contact.deleted");
        assertThat(deleted.get("mergedInto")).isEqualTo(String.valueOf(keep));
    }

    @Test
    void aRolledBackChangeWritesNoEvent() throws Exception {
        long id = create("{\"firstName\":\"Lee\",\"email\":\"lee@x.com\"}");

        // update() changes the entity, then rejects the birthday: the transaction rolls back.
        mvc.perform(json(put("/api/v1/contacts/" + id), """
                        {"firstName":"Changed","email":"lee@x.com","birthdayMonth":2}""")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest());

        assertThat(events("contact", id)).extracting(e -> e.get("type")).containsExactly("contact.created");
    }

    @Test
    void deletingATagUpdatesTheContactsThatHadIt() throws Exception {
        long id = create("{\"firstName\":\"Sam\",\"email\":\"sam@x.com\",\"tags\":[\"Gym\",\"Friends\"]}");

        mvc.perform(delete("/api/v1/contacts/tags/gym").header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent());

        Map<String, Object> updated = events("contact", id).getLast();
        assertThat(updated.get("type")).isEqualTo("contact.updated");
        assertThat(updated.get("tags")).isEqualTo("[\"Friends\"]");
    }

    @Test
    void deletingTheAccountEmitsOwnerDeleted() throws Exception {
        create("{\"firstName\":\"Kim\",\"email\":\"kim@x.com\"}");

        mvc.perform(json(delete("/api/v1/users/me"), "{\"password\":\"password123\"}").with(freshIp())
                .header("Authorization", owner.bearer())).andExpect(status().isNoContent());

        assertThat(only(events("user", owner.id())).get("type")).isEqualTo("contact.owner_deleted");
    }

    private long create(String body) throws Exception {
        MvcResult r = mvc.perform(json(post("/api/v1/contacts"), body).header("Authorization", owner.bearer()))
                .andExpect(status().isCreated()).andReturn();
        return ((Number) read(r, "$.id")).longValue();
    }

    /** Oldest first: each request is its own transaction, so created_at (now()) increases. */
    private List<Map<String, Object>> events(String aggregateType, long aggregateId) {
        return jdbc.queryForList("""
                SELECT type,
                       payload->>'ownerId' AS owner, payload->>'contactId' AS contact,
                       payload->>'email' AS email, payload->>'firstName' AS "firstName",
                       payload->>'favorite' AS favorite, (payload->'tags')::text AS tags,
                       payload->>'type' AS "interactionType", payload->>'note' AS note,
                       payload->>'occurredAt' AS "occurredAt", payload->>'mergedInto' AS "mergedInto"
                FROM outbox WHERE aggregate_type = ? AND aggregate_id = ?
                ORDER BY created_at""", aggregateType, String.valueOf(aggregateId));
    }

    private static Map<String, Object> only(List<Map<String, Object>> events) {
        assertThat(events).hasSize(1);
        return events.get(0);
    }
}
