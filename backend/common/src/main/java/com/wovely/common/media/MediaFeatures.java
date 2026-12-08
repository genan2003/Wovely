package com.wovely.common.media;

import java.util.List;

/**
 * What media knows about a photo's content for "find by photo" (PLAN.md 7.3, ADR 0008), from
 * {@code POST /internal/media/features} and {@code POST /internal/media/{id}/analyze}.
 *
 * @param phash          64-bit DCT perceptual hash; null until analysed
 * @param embedding      L2-normalised CLIP embedding; null while the vision service hasn't answered (pHash only)
 * @param embeddingModel which model made it; vectors of different models are never compared
 */
public record MediaFeatures(String mediaId, String ownerId, String purpose, String attachedTo, Long phash,
        List<Float> embedding, String embeddingModel) {

    public boolean hasEmbedding() {
        return embedding != null && !embedding.isEmpty();
    }
}
