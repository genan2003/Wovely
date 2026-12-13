package com.wovely.payments.models;

/** What happened to an order's money so far. {@code VOIDED}: the checkout was undone and can't be paid any more. */
public record OrderPayment(String orderId, String orderNumber, String buyerId, String sellerId, long paidCents,
        long refundedCents, long releasedCents, String status) {

    public static final String VOIDED = "VOIDED";

    /** Still in escrow. */
    public long heldCents() {
        return paidCents - refundedCents - releasedCents;
    }

    public boolean voided() {
        return VOIDED.equals(status);
    }
}
