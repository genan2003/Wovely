package com.wovely.notifications.services;

import java.time.Instant;
import java.util.EnumSet;

import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.payload.PreferencesRequest;
import com.wovely.notifications.repository.PreferencesRepository;

@Service
public class PreferencesService {

    private final PreferencesRepository repo;

    public PreferencesService(PreferencesRepository repo) {
        this.repo = repo;
    }

    /** The user's preferences, or the defaults if they never changed any. */
    public NotificationPreferences get(String userId) {
        return repo.findById(userId).orElseGet(() -> NotificationPreferences.defaults(userId));
    }

    public NotificationPreferences update(String userId, PreferencesRequest r) {
        if (r.language() != null && !NotificationPreferences.LANGUAGES.contains(r.language())) {
            throw ApiException.badRequest("language must be one of " + NotificationPreferences.LANGUAGES);
        }
        if (r.channels() != null) {
            r.channels().forEach((type, set) -> {
                if (NotificationPreferences.LOCKED_EMAIL.contains(type) && (set == null || !set.contains(EChannel.EMAIL))) {
                    throw ApiException.badRequest(type + " notices are always emailed: a suspended account cannot "
                            + "sign in to read them");
                }
            });
        }
        NotificationPreferences p = get(userId);
        if (r.language() != null) {
            p.setLanguage(r.language());
        }
        if (r.channels() != null) {
            r.channels().forEach((type, set) -> p.getChannels().put(type,
                    set == null || set.isEmpty() ? EnumSet.noneOf(EChannel.class) : EnumSet.copyOf(set)));
        }
        if (r.chatDigest() != null) {
            p.setChatDigest(r.chatDigest());
        }
        p.setUpdatedAt(Instant.now());
        return repo.save(p);
    }
}
