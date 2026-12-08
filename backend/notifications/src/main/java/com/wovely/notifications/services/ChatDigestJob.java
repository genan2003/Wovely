package com.wovely.notifications.services;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.notifications.clients.UserContactClient;
import com.wovely.notifications.models.Notification;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.repository.NotificationRepository;

/**
 * Chat by email (PLAN.md 8.3): every {@code notifications.digest-interval}, unread chat entries older than
 * {@code digest-min-age} become one email per person, and are marked so no later digest repeats them. People who
 * turned the digest off are marked without an email. A failed lookup or send leaves the entries for the next run.
 */
@Component
public class ChatDigestJob {

    private static final Logger log = LoggerFactory.getLogger(ChatDigestJob.class);

    private final NotificationRepository inbox;
    private final PreferencesService preferences;
    private final UserContactClient contacts;
    private final EmailSender email;
    private java.time.Duration minAge = java.time.Duration.ofMinutes(10);

    public ChatDigestJob(NotificationRepository inbox, PreferencesService preferences, UserContactClient contacts,
            EmailSender email) {
        this.inbox = inbox;
        this.preferences = preferences;
        this.contacts = contacts;
        this.email = email;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setProperties(com.wovely.notifications.config.NotificationProperties props) {
        this.minAge = props.digestMinAge();
    }

    @Scheduled(fixedDelayString = "${notifications.digest-interval:PT1H}",
            initialDelayString = "${notifications.digest-interval:PT1H}")
    public int run() {
        Instant now = Instant.now();
        Map<String, List<Notification>> byUser = new LinkedHashMap<>();
        for (Notification n : inbox.findDigestCandidates(now.minus(minAge))) {
            byUser.computeIfAbsent(n.getUserId(), k -> new java.util.ArrayList<>()).add(n);
        }
        int sent = 0;
        for (var entry : byUser.entrySet()) {
            List<String> ids = entry.getValue().stream().map(Notification::getId).toList();
            NotificationPreferences prefs = preferences.get(entry.getKey());
            try {
                if (prefs.isChatDigest()) {
                    var contact = contacts.find(entry.getKey()).orElse(null);
                    if (contact != null && contact.email() != null && !contact.email().isBlank()) {
                        email.sendDigest(contact.email(), contact.displayName(), prefs.getLanguage(),
                                entry.getValue().stream()
                                        .map(n -> new MessageTexts.Rendered(n.getTitle(), n.getBody())).toList(),
                                ids.size());
                        sent++;
                    }
                }
                inbox.markDigested(ids, now);
            } catch (RuntimeException e) {
                log.warn("Chat digest for {} not sent yet: {}", entry.getKey(), e.getMessage());
            }
        }
        return sent;
    }
}
