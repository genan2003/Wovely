package com.wovely.wovely.models;

/** Why an order is disputed (PLAN.md 9.2); when each applies is in DisputeRules. */
public enum EDisputeReason {
    NOT_RECEIVED, NOT_AS_DESCRIBED, RETURN_DENIED,
    /** Opened by an admin for any other reason. */
    OTHER
}
