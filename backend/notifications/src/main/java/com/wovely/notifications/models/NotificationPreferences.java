package com.wovely.notifications.models;

import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * What a user wants to hear about and where (PLAN.md 8.3). Missing types fall back to the defaults: every type in the
 * app and by email, except chat, which is in the app plus an hourly digest. Account notices (strikes, suspensions, bans)
 * are always emailed, because a suspended user cannot sign in to read the inbox.
 */
@Document(collection = "notification_preferences")
public class NotificationPreferences {

    public static final Set<String> LANGUAGES = Set.of("ro", "en");
    public static final String DEFAULT_LANGUAGE = "ro";
    /** Types whose email cannot be switched off. */
    public static final Set<ENotificationType> LOCKED_EMAIL = EnumSet.of(ENotificationType.ACCOUNT);

    @Id
    private String userId;
    private String language = DEFAULT_LANGUAGE;
    private Map<ENotificationType, Set<EChannel>> channels = new EnumMap<>(ENotificationType.class);
    private boolean chatDigest = true;
    private Instant updatedAt;

    public static NotificationPreferences defaults(String userId) {
        NotificationPreferences p = new NotificationPreferences();
        p.userId = userId;
        for (ENotificationType type : ENotificationType.values()) {
            p.channels.put(type, defaultChannels(type));
        }
        return p;
    }

    public static Set<EChannel> defaultChannels(ENotificationType type) {
        return type == ENotificationType.CHAT ? EnumSet.of(EChannel.IN_APP) : EnumSet.allOf(EChannel.class);
    }

    public boolean allows(ENotificationType type, EChannel channel) {
        if (channel == EChannel.EMAIL && LOCKED_EMAIL.contains(type)) {
            return true;
        }
        Set<EChannel> set = getChannels().get(type);
        return (set == null ? defaultChannels(type) : set).contains(channel);
    }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getLanguage() { return language == null ? DEFAULT_LANGUAGE : language; }
    public void setLanguage(String language) { this.language = language; }

    public Map<ENotificationType, Set<EChannel>> getChannels() {
        if (channels == null) {
            channels = new EnumMap<>(ENotificationType.class);
        }
        return channels;
    }

    public void setChannels(Map<ENotificationType, Set<EChannel>> channels) {
        this.channels = channels == null ? new EnumMap<>(ENotificationType.class) : new EnumMap<>(channels);
    }

    public boolean isChatDigest() { return chatDigest; }
    public void setChatDigest(boolean chatDigest) { this.chatDigest = chatDigest; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
