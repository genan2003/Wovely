package com.wovely.wovely.services;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.models.RefreshToken;
import com.wovely.wovely.repository.RefreshTokenRepository;

/**
 * Issues, rotates and revokes refresh tokens (PLAN.md 2.9, 11.2).
 *
 * <p>Every session is a pair: the refresh token (HttpOnly cookie, never readable by scripts) and a CSRF token
 * (readable cookie, echoed by the SPA in {@code X-XSRF-TOKEN}). Both are random; only their hashes are stored, and the
 * CSRF token is bound to its refresh token, so a forged cross-site request that carries the cookie but not the header
 * is refused before anything changes.
 *
 * <p>Rotation is one atomic {@code findAndModify} on {@code revoked: false}, so two concurrent refreshes of the same
 * token cannot both win. The loser — typically a second tab reloading at the same moment, since cookies are shared —
 * is answered from a short grace window instead of being treated as theft, as long as the successor token is still
 * live. Any other reuse of a spent token revokes all of the user's sessions.
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);

    /** The raw values handed to the browser once; nothing here is stored. */
    public record Session(String refreshToken, String csrfToken) {
    }

    /** Result of a successful rotation: the owner and the new session. */
    public record Rotation(String userId, Session session) {
    }

    private final SecureRandom random = new SecureRandom();
    private final RefreshTokenRepository repository;
    private final MongoTemplate mongo;
    private final Duration validity;
    private final Duration reuseGrace;

    public RefreshTokenService(RefreshTokenRepository repository, MongoTemplate mongo,
            @Value("${wovely.app.refreshExpirationMs:604800000}") long refreshExpirationMs,
            @Value("${wovely.app.refreshReuseGraceMs:10000}") long reuseGraceMs) {
        this.repository = repository;
        this.mongo = mongo;
        this.validity = Duration.ofMillis(refreshExpirationMs);
        this.reuseGrace = Duration.ofMillis(reuseGraceMs);
    }

    public Duration validity() {
        return validity;
    }

    /** Starts a new session for the user. */
    public Session issue(String userId) {
        Session session = newSession();
        store(userId, session);
        return session;
    }

    /**
     * Validates and rotates: the presented token is spent and a new session issued.
     *
     * @return empty when the token is unknown, expired or was reused (the latter also revokes every session)
     * @throws ApiException 403 when the CSRF token does not belong to the refresh token
     */
    public Optional<Rotation> rotate(String raw, String csrf) {
        if (isBlank(raw)) {
            return Optional.empty();
        }
        Optional<RefreshToken> found = repository.findByTokenHash(hash(raw));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        RefreshToken token = found.get();
        requireCsrf(token, csrf);
        Instant now = Instant.now();
        if (!token.isUnexpired(now)) {
            return Optional.empty();
        }
        if (token.isRevoked()) {
            return reuse(token, now);
        }
        Session next = newSession();
        RefreshToken claimed = mongo.findAndModify(
                Query.query(Criteria.where("tokenHash").is(token.getTokenHash()).and("revoked").is(false)),
                new Update().set("revoked", true).set("rotatedAt", now).set("replacedBy", hash(next.refreshToken())),
                RefreshToken.class);
        if (claimed == null) {
            // Another request rotated it between our read and our claim.
            return repository.findByTokenHash(token.getTokenHash()).flatMap(spent -> reuse(spent, now));
        }
        store(token.getUserId(), next);
        return Optional.of(new Rotation(token.getUserId(), next));
    }

    /**
     * Revokes the session the cookie belongs to. Unknown or missing tokens are ignored (sign-out is idempotent).
     *
     * @throws ApiException 403 when a known token comes without its CSRF token
     */
    public void revoke(String raw, String csrf) {
        if (isBlank(raw)) {
            return;
        }
        repository.findByTokenHash(hash(raw)).ifPresent(t -> {
            requireCsrf(t, csrf);
            t.setRevoked(true);
            repository.save(t);
        });
    }

    /** Signs the user out everywhere (used on ban/suspension and on detected token theft). */
    public void revokeAll(String userId) {
        List<RefreshToken> active = repository.findByUserIdAndRevokedFalse(userId);
        active.forEach(t -> t.setRevoked(true));
        repository.saveAll(active);
    }

    private Optional<Rotation> reuse(RefreshToken spent, Instant now) {
        boolean concurrent = spent.getRotatedAt() != null
                && !spent.getRotatedAt().plus(reuseGrace).isBefore(now)
                && successorIsLive(spent);
        if (concurrent) {
            // Same browser, same cookie, two requests in flight: answer the second one too.
            return Optional.of(new Rotation(spent.getUserId(), issue(spent.getUserId())));
        }
        log.warn("Reuse of a spent refresh token for user {}; revoking all of their sessions", spent.getUserId());
        revokeAll(spent.getUserId());
        return Optional.empty();
    }

    /** Sign-out and revocation mark the successor revoked, which closes the grace window early. */
    private boolean successorIsLive(RefreshToken spent) {
        if (spent.getReplacedBy() == null) {
            return false;
        }
        // Missing means the winner is still inserting it.
        return repository.findByTokenHash(spent.getReplacedBy()).map(t -> !t.isRevoked()).orElse(true);
    }

    private static void requireCsrf(RefreshToken token, String csrf) {
        boolean valid = token.getCsrfHash() != null && !isBlank(csrf)
                && MessageDigest.isEqual(token.getCsrfHash().getBytes(StandardCharsets.US_ASCII),
                        hash(csrf).getBytes(StandardCharsets.US_ASCII));
        if (!valid) {
            throw ApiException.forbidden("CSRF token missing or invalid");
        }
    }

    private void store(String userId, Session session) {
        repository.save(new RefreshToken(hash(session.refreshToken()), userId, hash(session.csrfToken()),
                Instant.now().plus(validity)));
    }

    private Session newSession() {
        return new Session(randomToken(), randomToken());
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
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
