package com.wovely.payments.models;

import java.util.List;
import java.util.Map;

/**
 * Proof that the books are right: all accounts together are zero, every balance equals its postings, and every order's
 * escrow equals what its payment says is held.
 */
public record TrialBalance(Map<AccountKind, Long> totals, long sumCents, List<Long> mismatchedAccounts,
        List<String> mismatchedOrders) {

    @com.fasterxml.jackson.annotation.JsonProperty
    public boolean balanced() {
        return sumCents == 0 && mismatchedAccounts.isEmpty() && mismatchedOrders.isEmpty();
    }
}
