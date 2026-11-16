package com.wovely.wovely.models;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Opaque refresh token (PLAN.md 2.9, 11.2). Only SHA-256 hashes are stored: of the token itself (sent to the
 * browser in an HttpOnly cookie) and of its CSRF companion (a readable cookie the SPA echoes in a header).
 * Tokens rotate on every use and are revoked on sign-out, ban and suspension.
 */
@Document(collection = "refresh_tokens")
public class RefreshToken {

    @Id
    private String id;

    @Indexed(unique = true)
    private String tokenHash;

    @Indexed
    private String userId;

    /** SHA-256 of the CSRF token issued with this refresh token; tokens from before 11.2 have none. */
    private String csrfHash;

    private Instant expiresAt;
    private boolean revoked;
    private Instant createdAt = Instant.now();

    /** Set when the token was spent by a rotation (not by sign-out or revocation). */
    private Instant rotatedAt;

    /** Hash of the token that replaced this one; a reuse inside the grace window needs it to still be live. */
    private String replacedBy;

    public RefreshToken() {
    }

    public RefreshToken(String tokenHash, String userId, String csrfHash, Instant expiresAt) {
        this.tokenHash = tokenHash;
        this.userId = userId;
        this.csrfHash = csrfHash;
        this.expiresAt = expiresAt;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getTokenHash() { return tokenHash; }
    public String getUserId() { return userId; }
    public String getCsrfHash() { return csrfHash; }
    public Instant getExpiresAt() { return expiresAt; }
    public boolean isRevoked() { return revoked; }
    public void setRevoked(boolean revoked) { this.revoked = revoked; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getRotatedAt() { return rotatedAt; }
    public void setRotatedAt(Instant rotatedAt) { this.rotatedAt = rotatedAt; }
    public String getReplacedBy() { return replacedBy; }
    public void setReplacedBy(String replacedBy) { this.replacedBy = replacedBy; }

    public boolean isUsable(Instant now) {
        return !revoked && isUnexpired(now);
    }

    public boolean isUnexpired(Instant now) {
        return expiresAt != null && expiresAt.isAfter(now);
    }
}
