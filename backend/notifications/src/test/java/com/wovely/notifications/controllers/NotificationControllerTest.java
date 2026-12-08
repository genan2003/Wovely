package com.wovely.notifications.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.wovely.common.error.ApiException;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.payload.NotificationDto;
import com.wovely.notifications.payload.NotificationPage;
import com.wovely.notifications.realtime.SseHub;
import com.wovely.notifications.services.InboxService;
import com.wovely.notifications.services.PreferencesService;
import com.wovely.notifications.support.SecuredWebMvcTest;
import com.wovely.notifications.support.TestTokens;

/** PLAN.md 8.3 — each user sees and changes only their own notifications. */
@WebMvcTest(NotificationController.class)
class NotificationControllerTest extends SecuredWebMvcTest {

    @MockitoBean InboxService inbox;
    @MockitoBean PreferencesService preferences;
    @MockitoBean SseHub sse;

    static final NotificationDto ONE = new NotificationDto("n-1", "ORDER_UPDATE", "Order ORD-1 is on its way",
            "Track it in your orders.", "/cart?tab=shipped", false, Instant.parse("2026-12-01T10:00:00Z"));

    @Test
    void listsTheCallersInboxNewestFirst() throws Exception {
        when(inbox.page(TestTokens.BUYER_ID, 0, 20)).thenReturn(new NotificationPage(List.of(ONE), 0, 20, 1, 1));
        mvc.perform(get("/api/notifications").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].id").value("n-1"))
            .andExpect(jsonPath("$.items[0].title").value("Order ORD-1 is on its way"))
            .andExpect(jsonPath("$.unread").value(1))
            .andExpect(jsonPath("$.items[0].userId").doesNotExist());
    }

    @Test
    void pageSizeIsCapped() throws Exception {
        mvc.perform(get("/api/notifications?size=500").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/notifications?page=-1").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isBadRequest());
        verify(inbox, never()).page(any(), anyInt(), anyInt());
    }

    @Test
    void everythingNeedsASignedInUser() throws Exception {
        mvc.perform(get("/api/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/notifications/unread-count")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/notifications/stream")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/notifications/preferences")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/notifications").header(AUTH,
                bearer(TestTokens.expired("testuser", TestTokens.BUYER_ID, "ROLE_USER"))))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void unreadCount() throws Exception {
        when(inbox.unread(TestTokens.SELLER_ID)).thenReturn(3L);
        mvc.perform(get("/api/notifications/unread-count").header(AUTH, bearer(TestTokens.seller())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(3));
    }

    @Test
    void markingSomeoneElsesNotificationReadIs404() throws Exception {
        org.mockito.Mockito.doThrow(ApiException.notFound("Notification not found")).when(inbox).markRead(TestTokens.OTHER_BUYER_ID, "n-1");
        mvc.perform(post("/api/notifications/n-1/read").header(AUTH, bearer(TestTokens.otherBuyer())))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/notifications/n-1/read").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isNoContent());
        verify(inbox).markRead(TestTokens.BUYER_ID, "n-1");
    }

    @Test
    void readAll() throws Exception {
        when(inbox.markAllRead(TestTokens.BUYER_ID)).thenReturn(4L);
        mvc.perform(post("/api/notifications/read-all").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.updated").value(4));
    }

    @Test
    void streamOpensAnEventStreamForTheCaller() throws Exception {
        when(sse.subscribe(eq(TestTokens.BUYER_ID))).thenReturn(new SseEmitter(0L));
        mvc.perform(get("/api/notifications/stream").header(AUTH, bearer(TestTokens.buyer()))
                .accept(MediaType.TEXT_EVENT_STREAM))
            .andExpect(request().asyncStarted());
        verify(sse).subscribe(TestTokens.BUYER_ID);
    }

    @Test
    void preferencesReadAndWrite() throws Exception {
        when(preferences.get(TestTokens.BUYER_ID)).thenReturn(NotificationPreferences.defaults(TestTokens.BUYER_ID));
        mvc.perform(get("/api/notifications/preferences").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.language").value("ro"))
            .andExpect(jsonPath("$.chatDigest").value(true))
            .andExpect(jsonPath("$.channels.ORDER_UPDATE.length()").value(2))
            .andExpect(jsonPath("$.lockedEmail[0]").value("ACCOUNT"))
            .andExpect(jsonPath("$.userId").doesNotExist());

        NotificationPreferences en = NotificationPreferences.defaults(TestTokens.BUYER_ID);
        en.setLanguage("en");
        when(preferences.update(eq(TestTokens.BUYER_ID), any())).thenReturn(en);
        mvc.perform(put("/api/notifications/preferences").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"language\":\"en\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.language").value("en"));
    }

    @Test
    void unknownNotificationTypeInPreferencesIs400() throws Exception {
        mvc.perform(put("/api/notifications/preferences").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"channels\":{\"SPAM\":[\"EMAIL\"]}}"))
            .andExpect(status().isBadRequest());
        verify(preferences, never()).update(any(), any());
    }
}
