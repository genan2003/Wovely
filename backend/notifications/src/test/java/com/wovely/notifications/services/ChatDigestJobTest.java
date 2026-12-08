package com.wovely.notifications.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.wovely.notifications.clients.UserContactClient;
import com.wovely.notifications.clients.UserContactClient.Contact;
import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.Notification;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.repository.NotificationRepository;

/** PLAN.md 8.3 — unread chat becomes one email per person, once. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatDigestJobTest {

    @Mock NotificationRepository inbox;
    @Mock PreferencesService preferences;
    @Mock UserContactClient contacts;
    @Mock EmailSender email;
    ChatDigestJob job;

    static Notification chat(String id, String userId) {
        Notification n = new Notification(userId, ENotificationType.CHAT, "chat.message", "ion wrote", "Hi", "/messages",
                "e-" + id);
        n.setId(id);
        n.setCreatedAt(Instant.now().minusSeconds(3600));
        return n;
    }

    @BeforeEach
    void setUp() {
        job = new ChatDigestJob(inbox, preferences, contacts, email);
        when(preferences.get(anyString())).thenAnswer(inv -> NotificationPreferences.defaults(inv.getArgument(0)));
        when(contacts.find(anyString())).thenAnswer(inv -> Optional.of(new Contact(inv.getArgument(0), "u",
                inv.getArgument(0) + "@wovely.test", null)));
    }

    @Test
    void oneEmailPerPersonThenTheEntriesAreMarkedDigested() {
        when(inbox.findDigestCandidates(any(Instant.class))).thenReturn(List.of(chat("1", "a"), chat("2", "a"),
                chat("3", "b")));

        assertThat(job.run()).isEqualTo(2);

        verify(email).sendDigest(eq("a@wovely.test"), anyString(), eq("ro"), anyList(), eq(2));
        verify(email).sendDigest(eq("b@wovely.test"), anyString(), eq("ro"), anyList(), eq(1));
        ArgumentCaptor<List<String>> marked = ArgumentCaptor.forClass(List.class);
        verify(inbox, org.mockito.Mockito.times(2)).markDigested(marked.capture(), any(Instant.class));
        assertThat(marked.getAllValues()).flatExtracting(l -> l).containsExactlyInAnyOrder("1", "2", "3");
    }

    @Test
    void peopleWhoTurnedTheDigestOffGetNoEmailButAreStillMarked() {
        NotificationPreferences off = NotificationPreferences.defaults("a");
        off.setChatDigest(false);
        when(preferences.get("a")).thenReturn(off);
        when(inbox.findDigestCandidates(any(Instant.class))).thenReturn(List.of(chat("1", "a")));

        assertThat(job.run()).isZero();

        verify(email, never()).sendDigest(anyString(), anyString(), anyString(), anyList(), anyInt());
        verify(inbox).markDigested(eq(List.of("1")), any(Instant.class));
    }

    @Test
    void aFailedLookupLeavesTheEntriesForTheNextRun() {
        when(inbox.findDigestCandidates(any(Instant.class))).thenReturn(List.of(chat("1", "a")));
        when(contacts.find("a")).thenThrow(new org.springframework.web.client.ResourceAccessException("down"));

        assertThat(job.run()).isZero();

        verify(inbox, never()).markDigested(anyList(), any(Instant.class));
    }
}
