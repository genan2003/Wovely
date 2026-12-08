package com.wovely.wovely.models;

/** What an emailed link proves or allows (PLAN.md 9.1). */
public enum EEmailTokenPurpose {
    /** Confirms an address: the one given at signup, or a new one after a change of email. */
    VERIFY_EMAIL,
    /** Sets a new password. */
    RESET_PASSWORD
}
