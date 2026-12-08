package com.wovely.wovely.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import com.wovely.wovely.models.EEmailTokenPurpose;
import com.wovely.wovely.models.EmailToken;
import com.wovely.wovely.repository.EmailTokenRepository;

/**
 * Single-use tokens for emailed links (PLAN.md 9.1): 256 random bits, stored as SHA-256 only. Using one is a single
 * {@code findAndModify} on "this hash, this purpose, not used, not expired", so two clicks can never both succeed.
 */
@Service
public class EmailTokenService {

    private final EmailTokenRepository repo;
    private final MongoTemplate mongo;
    private final SecureRandom random = new SecureRandom();

    public EmailTokenService(EmailTokenRepository repo, MongoTemplate mongo) {
        this.repo = repo;
        this.mongo = mongo;
    }

    /** A new token for {@code purpose}; the user's unused tokens of that purpose stop working. Returns the raw token. */
    public String issue(String userId, EEmailTokenPurpose purpose, String email, Duration ttl) {
        repo.deleteByUserIdAndPurposeAndUsedAtIsNull(userId, purpose);
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = Instant.now();
        EmailToken t = new EmailToken();
        t.setTokenHash(hash(raw));
        t.setUserId(userId);
        t.setPurpose(purpose);
        t.setEmail(email);
        t.setCreatedAt(now);
        t.setExpiresAt(now.plus(ttl));
        repo.save(t);
        return raw;
    }

    /** The token, marked used, if it exists for {@code purpose}, is unused and has not expired. */
    public Optional<EmailToken> consume(String raw, EEmailTokenPurpose purpose) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        Query query = new Query(where("tokenHash").is(hash(raw.strip())).and("purpose").is(purpose.name())
                .and("usedAt").is(null).and("expiresAt").gt(now));
        return Optional.ofNullable(mongo.findAndModify(query, new Update().set("usedAt", now),
                FindAndModifyOptions.options().returnNew(true), EmailToken.class));
    }

    static String hash(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
