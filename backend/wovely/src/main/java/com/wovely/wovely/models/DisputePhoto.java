package com.wovely.wovely.models;

import java.util.Map;

import com.wovely.common.events.MediaRef;

/** An evidence photo (PLAN.md 9.2): media id, description and signed renditions. Only shown inside its dispute. */
public record DisputePhoto(String mediaId, String alt, int width, int height, Map<String, String> urls) {

    public static DisputePhoto of(MediaRef ref, String alt) {
        return new DisputePhoto(ref.id(), alt, ref.width(), ref.height(), ref.urls());
    }
}
