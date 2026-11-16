package com.wovely.media.storage;

/** Object key layout: uploads land in {@code incoming/}, only validated re-encoded images reach {@code media/}. */
public final class MediaKeys {

    public static final String INCOMING_PREFIX = "incoming/";
    public static final String MEDIA_PREFIX = "media/";

    private MediaKeys() {
    }

    public static String incoming(String mediaId) {
        return INCOMING_PREFIX + mediaId;
    }

    public static String stored(String mediaId, String extension) {
        return MEDIA_PREFIX + mediaId + "." + extension;
    }
}
