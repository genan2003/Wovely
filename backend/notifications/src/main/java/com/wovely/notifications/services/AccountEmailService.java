package com.wovely.notifications.services;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.wovely.notifications.clients.UserContactClient;
import com.wovely.notifications.payload.AccountEmailRequest;

/**
 * Verification, change-of-email and password-reset emails (PLAN.md 9.1). They are sent whatever the notification
 * preferences say (the user asked for them), in the user's language, and are never stored in the inbox.
 */
@Service
public class AccountEmailService {

    private static final Logger log = LoggerFactory.getLogger(AccountEmailService.class);

    private final PreferencesService preferences;
    private final UserContactClient contacts;
    private final EmailSender email;
    private final MessageTexts texts;

    public AccountEmailService(PreferencesService preferences, UserContactClient contacts, EmailSender email,
            MessageTexts texts) {
        this.preferences = preferences;
        this.contacts = contacts;
        this.email = email;
        this.texts = texts;
    }

    public void send(AccountEmailRequest r) {
        String language = preferences.get(r.userId()).getLanguage();
        String key = "account." + r.kind().name().toLowerCase(Locale.ROOT);
        String page = r.kind() == AccountEmailRequest.Kind.RESET_PASSWORD ? "/reset-password" : "/verify-email";
        String link = page + "?token=" + URLEncoder.encode(r.token(), StandardCharsets.UTF_8);
        email.sendAccount(r.to(), name(r.userId()), language, texts.render(key, List.of(), language), link,
                key + ".cta");
    }

    /** The greeting's name, if core answers; the link matters more than the name. */
    private String name(String userId) {
        try {
            return contacts.find(userId).map(UserContactClient.Contact::displayName).orElse(null);
        } catch (RuntimeException e) {
            log.info("No name for user {} in an account email: {}", userId, e.getMessage());
            return null;
        }
    }
}
