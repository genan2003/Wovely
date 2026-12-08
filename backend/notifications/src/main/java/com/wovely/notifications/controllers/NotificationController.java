package com.wovely.notifications.controllers;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.wovely.common.error.ApiException;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.notifications.payload.NotificationPage;
import com.wovely.notifications.payload.PreferencesDto;
import com.wovely.notifications.payload.PreferencesRequest;
import com.wovely.notifications.realtime.SseHub;
import com.wovely.notifications.services.InboxService;
import com.wovely.notifications.services.PreferencesService;

/** The signed-in user's notifications (PLAN.md 8.3). Every operation is scoped to the caller's id from the JWT. */
@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    static final int MAX_PAGE_SIZE = 50;

    private final InboxService inbox;
    private final PreferencesService preferences;
    private final SseHub sse;

    public NotificationController(InboxService inbox, PreferencesService preferences, SseHub sse) {
        this.inbox = inbox;
        this.preferences = preferences;
        this.sse = sse;
    }

    @GetMapping
    public NotificationPage list(@AuthenticationPrincipal JwtPrincipal me,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw ApiException.badRequest("page must be ≥ 0 and size between 1 and " + MAX_PAGE_SIZE);
        }
        return inbox.page(me.userId(), page, size);
    }

    @GetMapping("/unread-count")
    public Map<String, Long> unreadCount(@AuthenticationPrincipal JwtPrincipal me) {
        return Map.of("count", inbox.unread(me.userId()));
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@AuthenticationPrincipal JwtPrincipal me, @PathVariable String id) {
        inbox.markRead(me.userId(), id);
    }

    @PostMapping("/read-all")
    public Map<String, Long> markAllRead(@AuthenticationPrincipal JwtPrincipal me) {
        return Map.of("updated", inbox.markAllRead(me.userId()));
    }

    /** Live stream: {@code notification} and {@code unread} events; starts with the current unread count. */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal JwtPrincipal me) {
        SseEmitter emitter = sse.subscribe(me.userId());
        sse.unread(me.userId(), inbox.unread(me.userId()));
        return emitter;
    }

    @GetMapping("/preferences")
    public PreferencesDto getPreferences(@AuthenticationPrincipal JwtPrincipal me) {
        return PreferencesDto.of(preferences.get(me.userId()));
    }

    @PutMapping("/preferences")
    public PreferencesDto updatePreferences(@AuthenticationPrincipal JwtPrincipal me,
            @RequestBody PreferencesRequest request) {
        return PreferencesDto.of(preferences.update(me.userId(), request));
    }
}
