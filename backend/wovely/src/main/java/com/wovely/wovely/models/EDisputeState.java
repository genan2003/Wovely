package com.wovely.wovely.models;

import java.util.EnumSet;
import java.util.Set;

/** Life of a dispute (PLAN.md 9.2, diagram {@code docs/diagrams/state/dispute-status.puml}). */
public enum EDisputeState {
    /** The seller has until {@code respondBy} to refund or contest. */
    OPEN,
    /** Contested, or the seller didn't answer: an admin decides. */
    UNDER_REVIEW,
    REFUNDED, SELLER_PAID, SPLIT,
    /** Taken back by whoever opened it; a buyer may open it again. */
    WITHDRAWN;

    public static final Set<EDisputeState> ACTIVE = EnumSet.of(OPEN, UNDER_REVIEW);

    public boolean isActive() {
        return ACTIVE.contains(this);
    }

    /** Decided: no new dispute and no return on this order. */
    public boolean isFinal() {
        return this == REFUNDED || this == SELLER_PAID || this == SPLIT;
    }
}
