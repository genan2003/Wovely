package com.wovely.wovely.idempotency;

import java.time.Duration;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;

import tools.jackson.databind.json.JsonMapper;

/**
 * What became of each Idempotency-Key, in Redis for 24 h (PLAN.md 10.4, ADR 0017). A key belongs to one user. It is
 * claimed atomically before the request runs and then holds the response, or is released if the request was rejected.
 */
public class IdempotencyStore {

    static final Duration KEPT_FOR = Duration.ofHours(24);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** {@code status} 0: the first request is still running, or its instance died before answering. */
    public record Entry(String fingerprint, int status, String contentType, String body) {

        public boolean inProgress() {
            return status == 0;
        }
    }

    private final StringRedisTemplate redis;

    public IdempotencyStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Empty when the key is now the caller's to use; otherwise what the request that used it first left behind. */
    public Optional<Entry> claim(String userId, String key, String fingerprint) {
        Entry mine = new Entry(fingerprint, 0, null, null);
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(name(userId, key), JSON.writeValueAsString(mine), KEPT_FOR))) {
            return Optional.empty();
        }
        String stored = redis.opsForValue().get(name(userId, key));
        // Released between the two commands: report it as running, so the client simply tries again
        return Optional.of(stored == null ? mine : JSON.readValue(stored, Entry.class));
    }

    public void complete(String userId, String key, String fingerprint, int status, String contentType, String body) {
        redis.opsForValue().set(name(userId, key),
                JSON.writeValueAsString(new Entry(fingerprint, status, contentType, body)), KEPT_FOR);
    }

    public void release(String userId, String key) {
        redis.delete(name(userId, key));
    }

    private static String name(String userId, String key) {
        return "idempotency:" + userId + ":" + key;
    }
}
