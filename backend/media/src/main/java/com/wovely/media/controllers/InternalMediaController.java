package com.wovely.media.controllers;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.events.MediaRef;
import com.wovely.media.payload.AttachRequest;
import com.wovely.media.payload.DetachRequest;
import com.wovely.media.payload.ImportRequest;
import com.wovely.media.services.MediaService;

/** Service-to-service only ({@code X-Internal-Api-Key}); never routed by the gateway or nginx. Used via MediaClient. */
@RestController
@RequestMapping("/internal/media")
public class InternalMediaController {

    private final MediaService media;

    private final com.wovely.media.services.MediaAnalyzer analyzer;

    public InternalMediaController(MediaService media, com.wovely.media.services.MediaAnalyzer analyzer) {
        this.analyzer = analyzer;
        this.media = media;
    }

    /** All-or-nothing ownership check, then the media is marked as used by {@code attachedTo} (IDOR guard). */
    @PostMapping("/attach")
    public List<MediaRef> attach(@Valid @RequestBody AttachRequest request) {
        return media.attach(request);
    }

    /** Media removed from a listing or review is released and deleted. */
    @PostMapping("/detach")
    public ResponseEntity<Void> detach(@Valid @RequestBody DetachRequest request) {
        media.detach(request);
        return ResponseEntity.noContent().build();
    }

    /** Migration of images hosted elsewhere (allowlisted hosts only). */
    /** Similarity features of ready photos, for the search index (PLAN.md 7.3). */
    @PostMapping("/features")
    public List<com.wovely.common.media.MediaFeatures> features(
            @Valid @RequestBody com.wovely.media.payload.FeaturesRequest request) {
        return analyzer.features(request.ids());
    }

    /** A seller's photo to search with, analysed now if it isn't yet; the owner must be the caller of search. */
    @PostMapping("/{id}/analyze")
    public com.wovely.common.media.MediaFeatures analyze(@PathVariable String id,
            @Valid @RequestBody com.wovely.media.payload.AnalyzeRequest request) {
        return analyzer.analyzeFor(id, request.ownerId());
    }

    @PostMapping("/import")
    public MediaRef importFrom(@Valid @RequestBody ImportRequest request) {
        return media.importFrom(request);
    }
}
