package com.wovely.wovely.models;

import java.util.Map;

import com.wovely.common.events.MediaRef;

/** An uploaded profile photo (the maker's workshop, PLAN.md 7.2): media id, alt text and the signed renditions. */
public record ProfileImage(String mediaId, String alt, int width, int height, Map<String, String> urls) {

    public static ProfileImage of(MediaRef ref, String alt) {
        return new ProfileImage(ref.id(), alt, ref.width(), ref.height(), ref.urls());
    }

    public String cardUrl() {
        return urls == null ? null : urls.get("card");
    }
}
