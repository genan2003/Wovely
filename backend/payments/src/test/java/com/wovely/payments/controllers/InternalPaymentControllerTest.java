package com.wovely.payments.controllers;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.wovely.common.error.ApiException;
import com.wovely.payments.models.OrderPayment;
import com.wovely.payments.services.LedgerService.Result;
import com.wovely.payments.support.SecuredWebMvcTest;
import com.wovely.payments.support.TestTokens;

/** What core calls during checkout; only with the service key. */
@WebMvcTest(InternalPaymentController.class)
class InternalPaymentControllerTest extends SecuredWebMvcTest {

    private static final String HOLD = "{\"orderNumber\":\"ORD-1\",\"buyerId\":\"b-1\",\"sellerId\":\"s-1\",\"amountCents\":2000}";

    private static OrderPayment payment(long paid, String status) {
        return new OrderPayment("o-1", "ORD-1", "b-1", "s-1", paid, 0, 0, status);
    }

    private static MockHttpServletRequestBuilder asService(MockHttpServletRequestBuilder request, String body) {
        return request.header(INTERNAL_HEADER, INTERNAL_KEY).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void holdsTheMoneyOfAnOrder() throws Exception {
        when(ledger.hold("o-1", "ORD-1", "b-1", "s-1", 2000)).thenReturn(new Result<>(payment(2000, "OPEN"), false));
        mvc.perform(asService(put("/internal/payments/orders/o-1/hold"), HOLD))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.paidCents").value(2000))
            .andExpect(jsonPath("$.status").value("OPEN"));
    }

    @Test
    void notEnoughMoneyIs409() throws Exception {
        when(ledger.hold("o-1", "ORD-1", "b-1", "s-1", 2000)).thenThrow(ApiException.conflict("Insufficient wallet balance"));
        mvc.perform(asService(put("/internal/payments/orders/o-1/hold"), HOLD))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value("Insufficient wallet balance"));
    }

    @Test
    void changesAndVoidsAHold() throws Exception {
        when(ledger.changeHold("o-1", "edit:o-1:2", 2500)).thenReturn(new Result<>(payment(2500, "OPEN"), false));
        mvc.perform(asService(put("/internal/payments/orders/o-1/hold-amount"),
                "{\"operationId\":\"2\",\"amountCents\":2500}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.paidCents").value(2500));

        when(ledger.voidHold("o-1")).thenReturn(new Result<>(payment(0, "VOIDED"), false));
        mvc.perform(asService(post("/internal/payments/orders/o-1/void"), ""))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VOIDED"));
    }

    @Test
    void creditsSeededUsers() throws Exception {
        when(ledger.topUp("u-1", 50_000, "seed:u-1")).thenReturn(new Result<>(50_000L, false));
        mvc.perform(asService(post("/internal/payments/top-ups"),
                "{\"operationKey\":\"seed:u-1\",\"userId\":\"u-1\",\"amountCents\":50000}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.balanceCents").value(50_000));
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"orderNumber\":\"ORD-1\",\"buyerId\":\"b-1\",\"sellerId\":\"s-1\",\"amountCents\":0}",
            "{\"orderNumber\":\"ORD-1\",\"buyerId\":\" \",\"sellerId\":\"s-1\",\"amountCents\":5}" })
    void incompleteHoldsAre400(String body) throws Exception {
        mvc.perform(asService(put("/internal/payments/orders/o-1/hold"), body)).andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }

    @Test
    void peopleCannotCallIt() throws Exception {
        for (String token : new String[] { TestTokens.buyer(), TestTokens.seller(), TestTokens.admin() }) {
            mvc.perform(put("/internal/payments/orders/o-1/hold").header(AUTH, bearer(token))
                    .contentType(MediaType.APPLICATION_JSON).content(HOLD)).andExpect(status().isForbidden());
        }
        mvc.perform(put("/internal/payments/orders/o-1/hold").header(INTERNAL_HEADER, "guess")
                .contentType(MediaType.APPLICATION_JSON).content(HOLD)).andExpect(status().isUnauthorized());
        verifyNoInteractions(ledger);
    }
}
