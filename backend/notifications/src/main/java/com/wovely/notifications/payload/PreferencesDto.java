package com.wovely.notifications.payload;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.NotificationPreferences;

/**
 * Preferences for the settings page: every type with its channels (defaults filled in), and the types whose email
 * cannot be switched off ({@code lockedEmail}).
 */
public record PreferencesDto(String language, Map<String, Set<EChannel>> channels, boolean chatDigest,
        List<String> lockedEmail) {

    public static PreferencesDto of(NotificationPreferences p) {
        Map<String, Set<EChannel>> channels = new LinkedHashMap<>();
        for (ENotificationType type : ENotificationType.values()) {
            Set<EChannel> set = new TreeSet<>();
            for (EChannel c : EChannel.values()) {
                if (p.allows(type, c)) {
                    set.add(c);
                }
            }
            channels.put(type.name(), set);
        }
        return new PreferencesDto(p.getLanguage(), channels, p.isChatDigest(),
                NotificationPreferences.LOCKED_EMAIL.stream().map(Enum::name).sorted().toList());
    }
}
