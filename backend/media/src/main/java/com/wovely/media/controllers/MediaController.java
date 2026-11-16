package com.wovely.media.controllers;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.security.JwtPrincipal;
import com.wovely.media.payload.CreateUploadRequest;
import com.wovely.media.payload.MediaResponse;
import com.wovely.media.payload.UploadTicket;
import com.wovely.media.services.MediaService;

/**
 * Uploads (PLAN.md 8.1). The file itself never passes through here: the browser PUTs it to the pre-signed URL from
 * {@code POST /uploads} (same origin, nginx → Garage), then confirms.
 */
@RestController
@RequestMapping("/api/media")
public class MediaController {

    private final MediaService media;

    public MediaController(MediaService media) {
        this.media = media;
    }

    /** 201 with a ticket; 400 type/size, 403 listing photo by a non-seller, 409 too many unfinished uploads. */
    @PostMapping("/uploads")
    public ResponseEntity<UploadTicket> createUpload(@Valid @RequestBody CreateUploadRequest request,
            @AuthenticationPrincipal JwtPrincipal caller) {
        return ResponseEntity.status(HttpStatus.CREATED).body(media.createUpload(request, caller));
    }

    /** 200 READY; 403 not yours, 404, 409 nothing uploaded / expired, 422 not an acceptable image. */
    @PostMapping("/{id}/confirm")
    public MediaResponse confirm(@PathVariable String id, @AuthenticationPrincipal JwtPrincipal caller) {
        return media.confirm(id, caller);
    }

    /** Public for ready listing/review/avatar media; otherwise owner or admin (404 for anyone else). */
    @GetMapping("/{id}")
    public MediaResponse get(@PathVariable String id, @AuthenticationPrincipal JwtPrincipal caller) {
        return media.get(id, caller);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id, @AuthenticationPrincipal JwtPrincipal caller) {
        media.delete(id, caller);
        return ResponseEntity.noContent().build();
    }
}
