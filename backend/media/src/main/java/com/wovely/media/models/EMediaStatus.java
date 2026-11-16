package com.wovely.media.models;

/**
 * PENDING → READY (validated and stored) | REJECTED (not an acceptable image) | EXPIRED (never confirmed);
 * PENDING/READY/REJECTED → DELETED. Only READY media can be attached anywhere.
 */
public enum EMediaStatus {
    PENDING, READY, REJECTED, EXPIRED, DELETED;

    public boolean isGone() {
        return this == EXPIRED || this == DELETED;
    }
}
