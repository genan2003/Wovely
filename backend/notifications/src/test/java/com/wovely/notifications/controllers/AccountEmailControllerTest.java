package com.wovely.notifications.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.notifications.payload.AccountEmailRequest;
import com.wovely.notifications.services.AccountEmailService;
import com.wovely.notifications.support.SecuredWebMvcTest;
import com.wovely.notifications.support.TestTokens;

/** PLAN.md 9.1 — only core (service key) may ask for account emails. */
@WebMvcTest(AccountEmailController.class)
class AccountEmailControllerTest extends SecuredWebMvcTest {

    static final String KEY = "test-internal-key";
    static final String BODY = "{\"userId\":\"u-1\",\"to\":\"ana@wovely.test\",\"kind\":\"RESET_PASSWORD\",\"token\":\"tok\"}";

    @MockitoBean AccountEmailService emails;

    @Test
    void coreCanAskForAnAccountEmail() throws Exception {
        mvc.perform(post("/internal/emails/account").header("X-Internal-Api-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isAccepted());
        verify(emails).send(new AccountEmailRequest("u-1", "ana@wovely.test", AccountEmailRequest.Kind.RESET_PASSWORD, "tok"));
    }

    @Test
    void nobodyElseCan() throws Exception {
        mvc.perform(post("/internal/emails/account").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/emails/account").header(AUTH, bearer(TestTokens.admin()))
                .contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isForbidden());
        verify(emails, never()).send(any());
    }

    @Test
    void anUnknownKindOrAMissingAddressIs400() throws Exception {
        mvc.perform(post("/internal/emails/account").header("X-Internal-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"u-1\",\"to\":\"ana@wovely.test\",\"kind\":\"SPAM\",\"token\":\"tok\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/internal/emails/account").header("X-Internal-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"u-1\",\"kind\":\"VERIFY_EMAIL\",\"token\":\"tok\"}"))
            .andExpect(status().isBadRequest());
        verify(emails, never()).send(any());
    }
}
