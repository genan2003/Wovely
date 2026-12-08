package com.wovely.wovely.models;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * A single-use emailed link (PLAN.md 9.1). Only the SHA-256 of the token is stored; the token itself exists only in
 * the email. {@code email} is the address the link was sent to (for a change of email, the new address). Expired
 * tokens are removed by MongoDB (TTL index on {@code expiresAt}).
 */
@Document(collection = "email_tokens")
public class EmailToken {

    @Id
    private String id;
    @Indexed(unique = true)
    private String tokenHash;
    @Indexed
    private String userId;
    private EEmailTokenPurpose purpose;
    private String email;
    private Instant createdAt;
    @Indexed(expireAfter = "0s")
    private Instant expiresAt;
    private Instant usedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getTokenHash() { return tokenHash; }
    public void setTokenHash(String tokenHash) { this.tokenHash = tokenHash; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public EEmailTokenPurpose getPurpose() { return purpose; }
    public void setPurpose(EEmailTokenPurpose purpose) { this.purpose = purpose; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public Instant getUsedAt() { return usedAt; }
    public void setUsedAt(Instant usedAt) { this.usedAt = usedAt; }
}
