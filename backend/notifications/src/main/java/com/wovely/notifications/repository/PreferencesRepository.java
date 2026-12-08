package com.wovely.notifications.repository;

import org.springframework.data.mongodb.repository.MongoRepository;

import com.wovely.notifications.models.NotificationPreferences;

public interface PreferencesRepository extends MongoRepository<NotificationPreferences, String> {
}
