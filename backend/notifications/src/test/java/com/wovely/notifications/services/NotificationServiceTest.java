package com.wovely.notifications.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.client.ResourceAccessException;

import com.wovely.notifications.clients.UserContactClient;
import com.wovely.notifications.clients.UserContactClient.Contact;
import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.EmailReceipt;
import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.Notification;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.realtime.SseHub;
import com.wovely.notifications.repository.EmailReceiptRepository;
import com.wovely.notifications.repository.NotificationRepository;

/** PLAN.md 8.3 — inbox once, email once, only where the user wants it. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationServiceTest {

    @Mock NotificationRepository inbox;
    @Mock EmailReceiptRepository receipts;
    @Mock PreferencesService preferences;
    @Mock UserContactClient contacts;
    @Mock EmailSender email;
    @Mock SseHub sse;
    NotificationService service;

    static final Outgoing SHIPPED = new Outgoing("buyer-1", ENotificationType.ORDER_UPDATE, "order.shipped.buyer",
            List.of("ORD-1"), "/cart?tab=shipped");

    @BeforeEach
    void setUp() {
        service = new NotificationService(inbox, receipts, preferences, contacts, email, sse, new MessageTexts());
        when(preferences.get(anyString())).thenAnswer(inv -> NotificationPreferences.defaults(inv.getArgument(0)));
        when(inbox.insert(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        when(contacts.find("buyer-1")).thenReturn(Optional.of(new Contact("buyer-1", "ana", "ana@wovely.test", "Ana")));
        when(receipts.existsById(anyString())).thenReturn(false);
    }

    @Test
    void writesTheInboxPushesItLiveAndEmailsOnce() {
        service.deliver("e-1", List.of(SHIPPED));

        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(inbox).insert(saved.capture());
        Notification n = saved.getValue();
        assertThat(n.getUserId()).isEqualTo("buyer-1");
        assertThat(n.getEventId()).isEqualTo("e-1");
        assertThat(n.getTitle()).contains("ORD-1"); // Romanian by default
        assertThat(n.isRead()).isFalse();
        verify(sse).publish(eq("buyer-1"), any());
        verify(email).send(eq("ana@wovely.test"), eq("Ana"), eq("ro"), any(MessageTexts.Rendered.class), eq("/cart?tab=shipped"));
        verify(receipts).save(any(EmailReceipt.class));
    }

    @Test
    void aDuplicateEventAddsNothingAndSendsNoSecondEmail() {
        when(inbox.insert(any(Notification.class))).thenThrow(new DuplicateKeyException("dup"));
        when(receipts.existsById("e-1:buyer-1")).thenReturn(true);

        service.deliver("e-1", List.of(SHIPPED));

        verify(sse, never()).publish(anyString(), any());
        verify(email, never()).send(anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void optedOutOfEmailGetsTheInboxEntryOnly() {
        NotificationPreferences prefs = NotificationPreferences.defaults("buyer-1");
        prefs.getChannels().put(ENotificationType.ORDER_UPDATE, EnumSet.of(EChannel.IN_APP));
        when(preferences.get("buyer-1")).thenReturn(prefs);

        service.deliver("e-1", List.of(SHIPPED));

        verify(inbox).insert(any(Notification.class));
        verify(email, never()).send(anyString(), anyString(), anyString(), any(), anyString());
        verify(contacts, never()).find(anyString());
    }

    @Test
    void optedOutOfBothGetsNothing() {
        NotificationPreferences prefs = NotificationPreferences.defaults("buyer-1");
        prefs.getChannels().put(ENotificationType.ORDER_UPDATE, EnumSet.noneOf(EChannel.class));
        when(preferences.get("buyer-1")).thenReturn(prefs);

        service.deliver("e-1", List.of(SHIPPED));

        verify(inbox, never()).insert(any(Notification.class));
        verify(email, never()).send(anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void englishSpeakersGetEnglishText() {
        NotificationPreferences prefs = NotificationPreferences.defaults("buyer-1");
        prefs.setLanguage("en");
        when(preferences.get("buyer-1")).thenReturn(prefs);

        service.deliver("e-1", List.of(SHIPPED));

        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(inbox).insert(saved.capture());
        assertThat(saved.getValue().getTitle()).isEqualTo("Order ORD-1 is on its way");
        verify(email).send(anyString(), anyString(), eq("en"), any(), anyString());
    }

    @Test
    void whenCoreIsDownTheInboxIsKeptAndTheEventIsRetried() {
        when(contacts.find("buyer-1")).thenThrow(new ResourceAccessException("core down"));

        assertThatThrownBy(() -> service.deliver("e-1", List.of(SHIPPED))).isInstanceOf(ResourceAccessException.class);

        verify(inbox).insert(any(Notification.class));
        verify(receipts, never()).save(any());
        // the retry: inbox entry exists already, the email goes out this time
        org.mockito.Mockito.doThrow(new DuplicateKeyException("dup")).when(inbox).insert(any(Notification.class));
        org.mockito.Mockito.doReturn(Optional.of(new Contact("buyer-1", "ana", "ana@wovely.test", "Ana")))
                .when(contacts).find("buyer-1");
        service.deliver("e-1", List.of(SHIPPED));
        verify(email, times(1)).send(anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void aUserWithoutAnEmailStillGetsTheInboxEntry() {
        when(contacts.find("buyer-1")).thenReturn(Optional.of(new Contact("buyer-1", "ana", " ", null)));

        service.deliver("e-1", List.of(SHIPPED));

        verify(inbox).insert(any(Notification.class));
        verify(email, never()).send(anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void chatIsNeverEmailedDirectlyOnlyByTheDigest() {
        Outgoing chat = new Outgoing("buyer-1", ENotificationType.CHAT, "chat.message", List.of("ion", "Hi"),
                "/messages");
        NotificationPreferences prefs = NotificationPreferences.defaults("buyer-1");
        prefs.getChannels().put(ENotificationType.CHAT, EnumSet.of(EChannel.IN_APP, EChannel.EMAIL));
        when(preferences.get("buyer-1")).thenReturn(prefs);

        service.deliver("e-5", List.of(chat));

        verify(inbox).insert(any(Notification.class));
        verify(email, never()).send(anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void accountNoticesAreEmailedEvenWhenEmailIsSwitchedOff() {
        Outgoing banned = new Outgoing("buyer-1", ENotificationType.ACCOUNT, "account.banned", List.of(), "/settings");
        NotificationPreferences prefs = NotificationPreferences.defaults("buyer-1");
        prefs.getChannels().put(ENotificationType.ACCOUNT, EnumSet.noneOf(EChannel.class));
        when(preferences.get("buyer-1")).thenReturn(prefs);

        service.deliver("e-4", List.of(banned));

        verify(email).send(anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void unknownRecipientsAreSkipped() {
        when(contacts.find("buyer-1")).thenReturn(Optional.empty());
        service.deliver("e-1", List.of(SHIPPED, new Outgoing(null, ENotificationType.ORDER_UPDATE,
                "order.shipped.buyer", List.of("ORD-1"), "/cart?tab=shipped")));
        verify(inbox, times(1)).insert(any(Notification.class));
        verify(email, never()).send(anyString(), anyString(), anyString(), any(), anyString());
    }

    @Test
    void everyTemplateKeyHasRomanianAndEnglishText() {
        MessageTexts texts = new MessageTexts();
        for (String key : NotificationRouter.TEMPLATE_KEYS) {
            for (String lang : List.of("ro", "en")) {
                MessageTexts.Rendered r = texts.render(key, List.of("A", "B"), lang);
                assertThat(r.title()).as("%s title in %s", key, lang).isNotBlank().doesNotContain(key);
                assertThat(r.body()).as("%s body in %s", key, lang).isNotBlank().doesNotContain(key);
            }
        }
        assertThat(Map.of("ro", texts.render("order.shipped.buyer", List.of("ORD-1"), "ro").title()))
                .doesNotContainValue(texts.render("order.shipped.buyer", List.of("ORD-1"), "en").title());
    }
}
