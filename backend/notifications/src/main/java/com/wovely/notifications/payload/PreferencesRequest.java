package com.wovely.notifications.payload;

import java.util.Map;
import java.util.Set;

import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.ENotificationType;

/** A change of preferences; anything left out (null) keeps its current value. */
public record PreferencesRequest(String language, Map<ENotificationType, Set<EChannel>> channels, Boolean chatDigest) {
}
