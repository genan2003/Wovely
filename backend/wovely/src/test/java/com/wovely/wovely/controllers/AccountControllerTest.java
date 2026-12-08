package com.wovely.wovely.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.wovely.services.AccountService;
import com.wovely.wovely.support.SecuredWebMvcTest;
import com.wovely.wovely.support.TestTokens;

/** PLAN.md 9.1 — signed-in users ask for a new link or a new address; always for themselves. */
@WebMvcTest(AccountController.class)
class AccountControllerTest extends SecuredWebMvcTest {

    @MockitoBean AccountService accounts;

    @Test
    void resendingTheLinkNeedsASession() throws Exception {
        mvc.perform(post("/api/user/me/verification-email")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/user/me/verification-email").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isAccepted());
        verify(accounts).resendVerification(TestTokens.BUYER_ID);
    }

    @Test
    void changingEmailIsForTheCallerOnly() throws Exception {
        mvc.perform(post("/api/user/me/email").contentType(MediaType.APPLICATION_JSON)
                .content("{\"newEmail\":\"new@wovely.test\",\"currentPassword\":\"secret\"}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/user/me/email").header(AUTH, bearer(TestTokens.buyer())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"newEmail\":\"new@wovely.test\",\"currentPassword\":\"secret\",\"userId\":\"" + TestTokens.OTHER_BUYER_ID + "\"}"))
            .andExpect(status().isAccepted());
        verify(accounts).requestEmailChange(TestTokens.BUYER_ID, "secret", "new@wovely.test");
    }

    @Test
    void aNewEmailMustLookLikeOneAndThePasswordIsRequired() throws Exception {
        mvc.perform(post("/api/user/me/email").header(AUTH, bearer(TestTokens.buyer())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"newEmail\":\"not-an-email\",\"currentPassword\":\"secret\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/user/me/email").header(AUTH, bearer(TestTokens.buyer())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"newEmail\":\"new@wovely.test\"}"))
            .andExpect(status().isBadRequest());
        verify(accounts, never()).requestEmailChange(any(), any(), any());
    }
}
