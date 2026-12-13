package com.wovely.payments.controllers;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;

import com.wovely.payments.models.AccountKind;
import com.wovely.payments.models.TrialBalance;
import com.wovely.payments.support.SecuredWebMvcTest;
import com.wovely.payments.support.TestTokens;

@WebMvcTest(LedgerAdminController.class)
class LedgerAdminControllerTest extends SecuredWebMvcTest {

    private static final String URL = "/api/admin/payments/trial-balance";

    @Test
    void adminsSeeWhetherTheBooksBalance() throws Exception {
        when(ledger.trialBalance()).thenReturn(new TrialBalance(
                Map.of(AccountKind.AVAILABLE, 700L, AccountKind.TOPUP_CLEARING, -700L), 0, List.of(), List.of()));
        mvc.perform(get(URL).header(AUTH, bearer(TestTokens.admin())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totals.AVAILABLE").value(700))
            .andExpect(jsonPath("$.sumCents").value(0))
            .andExpect(jsonPath("$.balanced").value(true));
    }

    @Test
    void nobodyElseDoes() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).header(AUTH, bearer(TestTokens.buyer()))).andExpect(status().isForbidden());
        mvc.perform(get(URL).header(AUTH, bearer(TestTokens.seller()))).andExpect(status().isForbidden());
    }
}
