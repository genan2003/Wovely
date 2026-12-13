package com.wovely.media.models;

/** What an upload is for; another service only accepts media uploaded for its purpose (PLAN.md 8.1). */
public enum EMediaPurpose {
    LISTING(true, true),
    REVIEW(false, true),
    AVATAR(false, true),
    CHAT(false, false),
    /** Evidence in a dispute (PLAN.md 9.2): core shows it to the buyer, the seller and admins only. */
    DISPUTE(false, false),
    /** A seller's photo to find one of their own listings with (PLAN.md 7.3); never attached, deleted after 1 h. */
    LOOKUP(true, false);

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

    /** Photos whose content is analysed (pHash + embedding) for "find by photo" (PLAN.md 7.3). */
    public boolean analysed() {
        return this == LISTING || this == LOOKUP;
    }

    /** Whether anyone may read the metadata of a ready item; chat and dispute media stay with their owner. */
    public boolean publiclyVisible() {
        return publiclyVisible;
    }
}
