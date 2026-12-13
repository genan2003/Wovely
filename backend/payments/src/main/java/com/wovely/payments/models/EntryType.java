package com.wovely.payments.models;

/** What a movement is. The first five are the wallet transaction types the SPA has always shown. */
public enum EntryType {
    TOP_UP,
    /** Buyer → escrow. */
    PAYMENT,
    /** Escrow → seller. */
    PAYOUT,
    /** Escrow → buyer. */
    REFUND,
    /** Seller → escrow: a refund after the seller was paid. The only entry that may take a user below zero. */
    PAYOUT_REVERSAL,
    ADJUSTMENT
}
