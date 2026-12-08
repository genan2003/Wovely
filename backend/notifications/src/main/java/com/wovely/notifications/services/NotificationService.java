package com.wovely.notifications.services;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import com.wovely.notifications.clients.UserContactClient;
import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.EmailReceipt;
import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.Notification;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.payload.NotificationDto;
import com.wovely.notifications.realtime.SseHub;
import com.wovely.notifications.repository.EmailReceiptRepository;
import com.wovely.notifications.repository.NotificationRepository;

/**
 * Delivers routed notifications (PLAN.md 8.3): inbox entry first (unique per event and user), pushed live, then the
 * email (once per event and user, via {@link EmailReceipt}). Anything that fails is thrown, so the listener retries
 * the event; what already succeeded is skipped on the retry. Chat is emailed only by {@link ChatDigestJob}.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationRepository inbox;
    private final EmailReceiptRepository receipts;
    private final PreferencesService preferences;
    private final UserContactClient contacts;
    private final EmailSender email;
    private final SseHub sse;
    private final MessageTexts texts;

    public NotificationService(NotificationRepository inbox, EmailReceiptRepository receipts,
            PreferencesService preferences, UserContactClient contacts, EmailSender email, SseHub sse,
            MessageTexts texts) {
        this.inbox = inbox;
        this.receipts = receipts;
        this.preferences = preferences;
        this.contacts = contacts;
        this.email = email;
        this.sse = sse;
        this.texts = texts;
    }

    public void deliver(String eventId, List<Outgoing> outgoing) {
        for (Outgoing o : outgoing) {
            if (o.userId() == null || o.userId().isBlank()) {
                continue;
            }
            NotificationPreferences prefs = preferences.get(o.userId());
            MessageTexts.Rendered text = texts.render(o.templateKey(), o.args(), prefs.getLanguage());
            if (prefs.allows(o.type(), EChannel.IN_APP)) {
                toInbox(eventId, o, text);
            }
            if (o.type() != ENotificationType.CHAT && prefs.allows(o.type(), EChannel.EMAIL)) {
                byEmail(eventId, o, prefs.getLanguage(), text);
            }
        }
    }

    private void toInbox(String eventId, Outgoing o, MessageTexts.Rendered text) {
        Notification saved;
        try {
            saved = inbox.insert(new Notification(o.userId(), o.type(), o.templateKey(), text.title(), text.body(),
                    o.link(), eventId));
        } catch (DuplicateKeyException already) {
            return; // redelivered event: the entry exists and was pushed then
        }
        sse.publish(o.userId(), NotificationDto.of(saved));
        sse.unread(o.userId(), inbox.countByUserIdAndReadFalse(o.userId()));
    }

    private void byEmail(String eventId, Outgoing o, String language, MessageTexts.Rendered text) {
        String receipt = EmailReceipt.idFor(eventId, o.userId());
        if (receipts.existsById(receipt)) {
            return;
        }
        var contact = contacts.find(o.userId()).orElse(null); // throws while core is unreachable → retried
        if (contact == null || contact.email() == null || contact.email().isBlank()) {
            log.info("No email address for user {}; {} stays in the inbox only", o.userId(), o.templateKey());
            return;
        }
        email.send(contact.email(), contact.displayName(), language, text, o.link());
        receipts.save(new EmailReceipt(receipt));
    }
}
