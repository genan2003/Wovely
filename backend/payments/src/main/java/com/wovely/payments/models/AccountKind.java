package com.wovely.payments.models;

/** Kinds of ledger accounts; the same list is checked by the database. */
public enum AccountKind {
    /** A user's spendable money. */
    AVAILABLE,
    /** Money held for one order until it is released or refunded. */
    ESCROW,
    /** Where top-ups come from: its negative balance is all the money ever put in. */
    TOPUP_CLEARING,
    /** Platform commission; stays empty until PLAN.md 9.4. */
    FEES,
    /** Differences found while moving the old MongoDB wallets. */
    MIGRATION_ADJUSTMENT
}
