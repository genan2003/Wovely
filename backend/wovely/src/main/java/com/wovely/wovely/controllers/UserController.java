package com.wovely.wovely.controllers;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.error.ApiException;
import com.wovely.common.media.MediaClient;
import com.wovely.wovely.models.ProfileImage;
import com.wovely.wovely.models.User;
import com.wovely.wovely.repository.UserRepository;

@RestController
@RequestMapping("/api/user")
public class UserController {

    private static final List<String> TEXT_FIELDS = List.of("fullName", "makerStory", "city", "region");

    @Autowired
    UserRepository userRepository;

    @Autowired
    MediaClient media;

    @GetMapping("/profile/{id}")
    @PreAuthorize("@ownership.selfOrAdmin(#id)")
    public ResponseEntity<?> getUserProfile(@PathVariable String id) {
        return userRepository.findById(id)
            .map(user -> {
                Map<String, Object> profile = new HashMap<>();
                profile.put("id", user.getId());
                profile.put("username", user.getUsername());
                profile.put("fullName", user.getFullName());
                profile.put("email", user.getEmail());
                profile.put("emailVerified", user.isEmailVerified()); // PLAN.md 9.1
                profile.put("pendingEmail", user.getPendingEmail());
                profile.put("makerStory", user.getMakerStory());
                profile.put("workshopImage", user.getWorkshopImage());
                profile.put("workshopImageUrl", user.getWorkshopImageUrl());
                profile.put("city", user.getCity());
                profile.put("region", user.getRegion());
                return ResponseEntity.ok(profile);
            })
            .orElse(ResponseEntity.notFound().build());
    }

    /**
     * Updates the fields present in the body. {@code workshopImage}: {@code {mediaId, alt}} of the caller's own
     * AVATAR upload (PLAN.md 7.2), or {@code null} to remove it. {@code workshopImageUrl} is read-only now (400).
     */
    @PutMapping("/profile/{id}")
    @PreAuthorize("@ownership.selfOrAdmin(#id)")
    public ResponseEntity<?> updateProfile(@PathVariable String id, @RequestBody Map<String, Object> data) {
        User user = userRepository.findById(id).orElse(null);
        if (user == null) {
            return ResponseEntity.notFound().build();
        }
        if (data.containsKey("workshopImageUrl")) {
            throw ApiException.badRequest("workshopImageUrl is read-only now: upload a photo and send workshopImage");
        }
        for (String field : TEXT_FIELDS) {
            if (data.containsKey(field) && data.get(field) != null && !(data.get(field) instanceof String)) {
                throw ApiException.badRequest(field + " must be text");
            }
        }
        if (data.containsKey("fullName")) user.setFullName((String) data.get("fullName"));
        if (data.containsKey("makerStory")) user.setMakerStory((String) data.get("makerStory"));
        if (data.containsKey("city")) user.setCity((String) data.get("city"));
        if (data.containsKey("region")) user.setRegion((String) data.get("region"));
        String previous = user.getWorkshopImage() == null ? null : user.getWorkshopImage().mediaId();
        if (data.containsKey("workshopImage")) {
            user.setWorkshopImage(workshopImage(data.get("workshopImage"), user));
        }
        userRepository.save(user);
        String current = user.getWorkshopImage() == null ? null : user.getWorkshopImage().mediaId();
        if (previous != null && !previous.equals(current)) {
            media.detachAndDelete(List.of(previous), target(user.getId()));
        }
        return ResponseEntity.ok(Map.of("message", "Profile updated successfully"));
    }

    static String target(String userId) {
        return "user:" + userId + ":workshop";
    }

    /** The photo must be the caller's own upload: an admin editing a profile attaches the admin's upload. */
    private ProfileImage workshopImage(Object value, User user) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> map) || !(map.get("mediaId") instanceof String mediaId) || mediaId.isBlank()) {
            throw ApiException.badRequest("workshopImage needs a mediaId");
        }
        Object altValue = map.get("alt");
        if (!(altValue instanceof String alt) || alt.isBlank() || alt.length() > 200) {
            throw ApiException.badRequest("Describe the workshop photo (alt text, up to 200 characters)");
        }
        if (user.getWorkshopImage() != null && user.getWorkshopImage().mediaId().equals(mediaId.trim())) {
            ProfileImage same = user.getWorkshopImage();
            return new ProfileImage(same.mediaId(), alt.trim(), same.width(), same.height(), same.urls());
        }
        var caller = com.wovely.wovely.security.OwnershipGuard.current();
        String actor = caller != null ? caller.getId() : user.getId();
        var ref = media.attach(actor, "AVATAR", List.of(mediaId.trim()), target(user.getId())).get(0);
        return ProfileImage.of(ref, alt.trim());
    }
}
