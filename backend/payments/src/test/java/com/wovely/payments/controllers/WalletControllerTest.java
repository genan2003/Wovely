package com.wovely.payments.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.wovely.common.error.ApiException;
import com.wovely.payments.models.EntryType;
import com.wovely.payments.models.WalletLine;
import com.wovely.payments.services.LedgerService.Result;
import com.wovely.payments.support.SecuredWebMvcTest;
import com.wovely.payments.support.TestTokens;

/** The wallet API the SPA already uses (PLAN.md 3.7, 10.4), now answered by the ledger. */
@WebMvcTest(WalletController.class)
class WalletControllerTest extends SecuredWebMvcTest {

    private static final String KEY = "0b0f7a52-2f0e-4c1c-9d8e-1f2a3b4c5d6e";

    private static MockHttpServletRequestBuilder topUp(String body) {
        return post("/api/wallet/top-up").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void balanceIsTheCallersOwn() throws Exception {
        when(ledger.balanceCents(TestTokens.BUYER_ID)).thenReturn(2750L);
        mvc.perform(get("/api/wallet").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.balanceCents").value(2750))
            .andExpect(jsonPath("$.balance").value(27.5))
            .andExpect(jsonPath("$.currency").value("RON"));
    }

    @Test
    void transactionsKeepTheFieldsTheSpaReads() throws Exception {
        when(ledger.lines(TestTokens.BUYER_ID, 5)).thenReturn(List.of(new WalletLine("7", TestTokens.BUYER_ID,
                EntryType.PAYMENT, -2000, 500, "o-1", "Order ORD-1", Instant.parse("2026-12-13T10:00:00Z"))));
        mvc.perform(get("/api/wallet/transactions?limit=5").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value("7"))
            .andExpect(jsonPath("$[0].type").value("PAYMENT"))
            .andExpect(jsonPath("$[0].amountCents").value(-2000))
            .andExpect(jsonPath("$[0].balanceAfterCents").value(500))
            .andExpect(jsonPath("$[0].orderId").value("o-1"))
            .andExpect(jsonPath("$[0].description").value("Order ORD-1"))
            .andExpect(jsonPath("$[0].createdAt").value("2026-12-13T10:00:00Z"));
    }

    @Test
    void topUpCreditsTheCallerWhateverTheBodySays() throws Exception {
        when(ledger.topUp(eq(TestTokens.BUYER_ID), eq(10_050L), anyString())).thenReturn(new Result<>(12_800L, false));
        mvc.perform(topUp("{\"amount\":100.50,\"userId\":\"buyer-2\",\"cardNumber\":\"4111\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.balanceCents").value(12_800))
            .andExpect(header().doesNotExist("Idempotency-Replayed"));
    }

    @Test
    void theIdempotencyKeyBelongsToTheCaller() throws Exception {
        when(ledger.topUp(TestTokens.BUYER_ID, 1000, "topup:" + TestTokens.BUYER_ID + ":" + KEY))
            .thenReturn(new Result<>(1000L, true));
        mvc.perform(topUp("{\"amount\":10}").header("Idempotency-Key", KEY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.balanceCents").value(1000))
            .andExpect(header().string("Idempotency-Replayed", "true"));
    }

    @Test
    void withoutAKeyEveryTopUpIsNew() throws Exception {
        java.util.Set<String> keys = new java.util.HashSet<>();
        when(ledger.topUp(any(), anyLong(), startsWith("topup:" + TestTokens.BUYER_ID + ":"))).thenAnswer(inv -> {
            keys.add(inv.getArgument(2));
            return new Result<>(1L, false);
        });
        mvc.perform(topUp("{\"amount\":10}")).andExpect(status().isOk());
        mvc.perform(topUp("{\"amount\":10}")).andExpect(status().isOk());
        assertThat(keys).hasSize(2);
    }

    @Test
    void aReusedKeyIs422() throws Exception {
        when(ledger.topUp(any(), anyLong(), anyString())).thenThrow(new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                "This key was already used for a different request"));
        mvc.perform(topUp("{\"amount\":10}").header("Idempotency-Key", KEY))
            .andExpect(status().is(422))
            .andExpect(jsonPath("$.message").value("This key was already used for a different request"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "short", "has spaces in the key", "colon:separated:key" })
    void aMalformedKeyIs400(String key) throws Exception {
        mvc.perform(topUp("{\"amount\":10}").header("Idempotency-Key", key))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Idempotency-Key")));
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"amount\":0}", "{\"amount\":-5}", "{\"amount\":5000.01}", "{\"amount\":1.001}",
            "{\"amount\":\"abc\"}", "{" })
    void invalidAmountsAre400(String body) throws Exception {
        mvc.perform(topUp(body)).andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }

    @Test
    void theLargestTopUpIsAccepted() throws Exception {
        when(ledger.topUp(any(), anyLong(), anyString())).thenReturn(new Result<>(500_000L, false));
        mvc.perform(topUp("{\"amount\":5000.00}")).andExpect(status().isOk());
        verify(ledger).topUp(eq(TestTokens.BUYER_ID), eq(500_000L), anyString());
    }

    @Test
    void aBusyDatabaseIs503NotAnUnknownError() throws Exception {
        when(ledger.topUp(any(), anyLong(), anyString())).thenThrow(new CannotAcquireLockException("lock timeout"));
        mvc.perform(topUp("{\"amount\":10}"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().exists("Retry-After"))
            .andExpect(jsonPath("$.message").value("The wallet isn't available right now. Try again in a moment"));
    }

    @Test
    void onlySignedInPeopleHaveAWallet() throws Exception {
        mvc.perform(get("/api/wallet")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/wallet/transactions")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/wallet/top-up").contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/wallet").header(INTERNAL_HEADER, INTERNAL_KEY)).andExpect(status().is4xxClientError());
        verifyNoInteractions(ledger);
    }
}
