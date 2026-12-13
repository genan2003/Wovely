package com.wovely.wovely.clients;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import com.wovely.common.error.ApiException;

import tools.jackson.databind.json.JsonMapper;

/**
 * Payments, the owner of wallet money (PLAN.md 8.4, ADR 0010): the calls a person waits for. Refunds and payouts are not
 * here, they travel in the order's outbox (see {@code SettlementInstructions}).
 *
 * <p>409 is a definite "no" and is passed on. Everything else is a 503 that says nothing about whether the request was
 * carried out: callers must void or repeat, which every endpoint allows.
 */
@Component
public class PaymentsClient {

    private static final Logger log = LoggerFactory.getLogger(PaymentsClient.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record OldTransaction(String id, String userId, String type, long amountCents, String orderId,
            String orderNumber, String buyerId, String sellerId, String description, Instant createdAt) {
    }

    public record ExpectedWallet(String userId, long balanceCents) {
    }

    public record ExpectedOrder(String orderId, long heldCents) {
    }

    public record Difference(String id, long expectedCents, long actualCents) {
    }

    public record CheckResult(List<Difference> adjustedWallets, List<Difference> mismatchedOrders) {
    }

    private final RestTemplate rest;
    private final String base;

    public PaymentsClient(RestTemplate rest,
            @Value("${payments.internal.url:http://localhost:8087/internal/payments}") String paymentsInternalUrl) {
        this.rest = rest;
        this.base = paymentsInternalUrl;
    }

    /** Takes the order's total from the buyer into escrow; 409 without enough money. */
    public void hold(String orderId, String orderNumber, String buyerId, String sellerId, long cents) {
        call(HttpMethod.PUT, "/orders/{id}/hold", Map.of("orderNumber", orderNumber, "buyerId", buyerId, "sellerId",
                sellerId, "amountCents", cents), Map.class, orderId);
    }

    /** The order's total changed: charges or returns the difference; 409 without enough money. */
    public void changeHold(String orderId, String operationId, long cents) {
        call(HttpMethod.PUT, "/orders/{id}/hold-amount", Map.of("operationId", operationId, "amountCents", cents),
                Map.class, orderId);
    }

    /** Undoes {@link #hold}, whether or not it ever arrived. */
    public void voidHold(String orderId) {
        call(HttpMethod.POST, "/orders/{id}/void", null, Map.class, orderId);
    }

    /** Demo credit, once per key. */
    public void topUp(String operationKey, String userId, long cents) {
        call(HttpMethod.POST, "/top-ups", Map.of("operationKey", operationKey, "userId", userId, "amountCents", cents),
                Map.class);
    }

    // ------------------------------------------------------------------ one-off import (WalletMigration)

    /** @return true if the old wallets were imported before */
    public boolean startImport() {
        return Boolean.TRUE.equals(call(HttpMethod.POST, "/import/start", null, Map.class).get("finished"));
    }

    public void importTransactions(List<OldTransaction> batch) {
        call(HttpMethod.POST, "/import/transactions", batch, Map.class);
    }

    public CheckResult checkImport(List<ExpectedWallet> wallets, List<ExpectedOrder> orders) {
        return call(HttpMethod.POST, "/import/check", Map.of("wallets", wallets, "orders", orders), CheckResult.class);
    }

    public void finishImport() {
        call(HttpMethod.POST, "/import/finish", null, Map.class);
    }

    private <T> T call(HttpMethod method, String path, Object body, Class<T> answer, Object... variables) {
        try {
            return rest.exchange(base + path, method, new HttpEntity<>(body), answer, variables).getBody();
        } catch (HttpClientErrorException.Conflict e) {
            throw ApiException.conflict(messageOf(e));
        } catch (RestClientException e) {
            log.error("Payments did not carry out {} {}: {}", method, path, e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Payments service unavailable");
        }
    }

    private static String messageOf(HttpClientErrorException e) {
        try {
            return JSON.readTree(e.getResponseBodyAsString()).path("message").asString("Payment refused");
        } catch (RuntimeException unreadable) {
            return "Payment refused";
        }
    }
}
