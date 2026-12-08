package com.wovely.wovely.controllers;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;

import com.wovely.wovely.support.SecuredWebMvcTest;
import com.wovely.wovely.support.TestTokens;

/** PLAN.md 8.3 — notifications looks up where to send an email; nobody else may. */
@WebMvcTest(InternalUserController.class)
class InternalUserControllerTest extends SecuredWebMvcTest {

    static final String KEY = "test-internal-key";

    @Test
    void withServiceKeyReturnsTheContactOnly() throws Exception {
        mvc.perform(get("/internal/users/" + TestTokens.BUYER_ID + "/contact").header("X-Internal-Api-Key", KEY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(TestTokens.BUYER_ID))
            .andExpect(jsonPath("$.email").isNotEmpty())
            .andExpect(jsonPath("$.username").isNotEmpty())
            .andExpect(jsonPath("$.password").doesNotExist())
            .andExpect(jsonPath("$.addresses").doesNotExist());
    }

    @Test
    void unknownUserIsNotFound() throws Exception {
        mvc.perform(get("/internal/users/ghost/contact").header("X-Internal-Api-Key", KEY))
            .andExpect(status().isNotFound());
    }

    @Test
    void notReachableWithAUserToken() throws Exception {
        String url = "/internal/users/" + TestTokens.BUYER_ID + "/contact";
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).header(AUTH, bearer(TestTokens.admin()))).andExpect(status().isForbidden());
        mvc.perform(get(url).header(AUTH, bearer(TestTokens.buyer()))).andExpect(status().isForbidden());
    }
}
