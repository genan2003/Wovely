package com.wovely.search.controllers;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.security.JwtPrincipal;
import com.wovely.search.photos.PhotoLookupService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * "Find by photo" for sellers recording a manual order (PLAN.md 7.3): the photo is uploaded to media first (purpose
 * LOOKUP), then searched with here. Only the caller's own photo, only the caller's own listings.
 */
@RestController
public class PhotoLookupController {

    public record LookupRequest(@NotBlank @Size(max = 64) String mediaId) {
    }

    private final PhotoLookupService lookup;

    public PhotoLookupController(PhotoLookupService lookup) {
        this.lookup = lookup;
    }

    @PostMapping("/api/search/photo-lookup")
    public PhotoLookupService.Result lookup(@Valid @RequestBody LookupRequest request,
            @AuthenticationPrincipal JwtPrincipal caller) {
        return lookup.lookup(request.mediaId(), caller.userId());
    }
}
