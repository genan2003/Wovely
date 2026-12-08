package com.wovely.notifications.realtime;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.wovely.notifications.payload.NotificationDto;

/**
 * Live push of the inbox over Server-Sent Events (PLAN.md 8.3). Each open tab holds one stream; events are
 * {@code notification} (a new entry) and {@code unread} (the bell count). A comment every 25 s keeps proxies from
 * closing idle streams; a broken stream is dropped and the SPA reconnects. Streams live in this instance's memory
 * (one instance today; several would fan out through RabbitMQ, see ADR 0009).
 */
@Component
public class SseHub {

    private static final Logger log = LoggerFactory.getLogger(SseHub.class);

    private final Map<String, Set<SseEmitter>> streams = new ConcurrentHashMap<>();
    private final long timeoutMs;

    public SseHub(@Value("${notifications.sse-timeout-ms:1800000}") long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public SseEmitter subscribe(String userId) {
        SseEmitter emitter = new SseEmitter(timeoutMs);
        streams.computeIfAbsent(userId, k -> new CopyOnWriteArraySet<>()).add(emitter);
        Runnable remove = () -> drop(userId, emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        return emitter;
    }

    public void publish(String userId, NotificationDto notification) {
        send(userId, SseEmitter.event().name("notification").id(notification.id()).data(notification,
                MediaType.APPLICATION_JSON));
    }

    public void unread(String userId, long count) {
        send(userId, SseEmitter.event().name("unread").data(Map.of("count", count), MediaType.APPLICATION_JSON));
    }

    public int connections(String userId) {
        return streams.getOrDefault(userId, Set.of()).size();
    }

    @Scheduled(fixedRateString = "${notifications.sse-heartbeat-ms:25000}")
    public void heartbeat() {
        streams.forEach((userId, set) -> set.forEach(e -> trySend(userId, e, SseEmitter.event().comment("keep-alive"))));
    }

    private void send(String userId, SseEmitter.SseEventBuilder event) {
        streams.getOrDefault(userId, Set.of()).forEach(e -> trySend(userId, e, event));
    }

    private void trySend(String userId, SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
        } catch (IOException | IllegalStateException e) {
            log.debug("Dropping a closed stream of {}: {}", userId, e.getMessage());
            drop(userId, emitter);
        }
    }

    private void drop(String userId, SseEmitter emitter) {
        streams.computeIfPresent(userId, (k, set) -> {
            set.remove(emitter);
            return set.isEmpty() ? null : set;
        });
    }
}
