package com.wovely.products.models;

import java.util.Map;

import com.wovely.common.events.MediaRef;

/**
 * A photo of a listing or review (PLAN.md 7.2): the media id, the seller's alt text (required, a11y), and a copy of
 * the signed renditions so the catalog renders without calling the media service.
 */
public record ListingImage(String mediaId, String alt, int width, int height, Map<String, String> urls) {

    public static ListingImage of(MediaRef ref, String alt) {
        return new ListingImage(ref.id(), alt, ref.width(), ref.height(), ref.urls());
    }

    public ListingImage withAlt(String newAlt) {
        return new ListingImage(mediaId, newAlt, width, height, urls);
    }

    /** The rendition most screens use for a single picture. */
    public String cardUrl() {
        return urls == null ? null : urls.get("card");
    }
}
