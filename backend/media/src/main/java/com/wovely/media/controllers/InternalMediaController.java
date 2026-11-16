package com.wovely.media.controllers;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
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

    public InternalMediaController(MediaService media) {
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
    @PostMapping("/import")
    public MediaRef importFrom(@Valid @RequestBody ImportRequest request) {
        return media.importFrom(request);
    }
}
