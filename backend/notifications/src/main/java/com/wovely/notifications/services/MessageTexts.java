package com.wovely.notifications.services;

import java.util.List;
import java.util.Locale;

import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.stereotype.Component;

import com.wovely.notifications.models.NotificationPreferences;

/** Notification and email texts in Romanian and English ({@code i18n/notifications_{ro,en}.properties}). */
@Component
public class MessageTexts {

    /** A title (also the email subject) and a body, ready to show. */
    public record Rendered(String title, String body) {
    }

    private final ResourceBundleMessageSource messages = new ResourceBundleMessageSource();

    public MessageTexts() {
        messages.setBasename("i18n/notifications");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        messages.setUseCodeAsDefaultMessage(false);
    }

    public Rendered render(String templateKey, List<String> args, String language) {
        Object[] a = args.toArray();
        return new Rendered(text(templateKey + ".title", language, a), text(templateKey + ".body", language, a).strip());
    }

    public String text(String key, String language, Object... args) {
        return messages.getMessage(key, args, locale(language));
    }

    static Locale locale(String language) {
        return Locale.forLanguageTag(NotificationPreferences.LANGUAGES.contains(language) ? language
                : NotificationPreferences.DEFAULT_LANGUAGE);
    }
}
