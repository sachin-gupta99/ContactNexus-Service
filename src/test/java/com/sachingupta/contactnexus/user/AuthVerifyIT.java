package com.sachingupta.contactnexus.user;

import com.sachingupta.contactnexus.IntegrationTest;
import org.junit.jupiter.api.Test;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** GET /api/v1/auth/verify: how ContactNexus-AI checks a user's access token. */
class AuthVerifyIT extends IntegrationTest {

    @Test
    void validTokenReturnsTheUser() throws Exception {
        TestUser u = newUser();
        mvc.perform(get("/api/v1/auth/verify").header("Authorization", u.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(u.id()))
                .andExpect(jsonPath("$.email").value(u.email()))
                .andExpect(jsonPath("$.name").isNotEmpty())
                .andExpect(jsonPath("$.profile").doesNotExist());
    }

    @Test
    void missingOrGarbageTokenIs401() throws Exception {
        mvc.perform(get("/api/v1/auth/verify")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/verify").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deletedAccountIs401() throws Exception {
        TestUser u = newUser();
        mvc.perform(json(delete("/api/v1/users/me"), "{\"password\":\"password123\"}").with(freshIp())
                .header("Authorization", u.bearer())).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/auth/verify").header("Authorization", u.bearer()))
                .andExpect(status().isUnauthorized());
    }
}
