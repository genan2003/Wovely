package com.wovely.media.models;

/** What an upload is for; another service only accepts media uploaded for its purpose (PLAN.md 8.1). */
public enum EMediaPurpose {
    LISTING(true, true),
    REVIEW(false, true),
    AVATAR(false, true),
    CHAT(false, false);

    private final boolean sellersOnly;
    private final boolean publiclyVisible;

    EMediaPurpose(boolean sellersOnly, boolean publiclyVisible) {
        this.sellersOnly = sellersOnly;
        this.publiclyVisible = publiclyVisible;
    }

    /** Listing photos can only be uploaded by sellers (and admins). */
    public boolean sellersOnly() {
        return sellersOnly;
    }

    /** Whether anyone may read the metadata of a ready item; chat media stays with its owner. */
    public boolean publiclyVisible() {
        return publiclyVisible;
    }
}
