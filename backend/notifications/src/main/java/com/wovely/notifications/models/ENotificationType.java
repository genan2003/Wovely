package com.wovely.notifications.models;

/** What a notification is about; preferences are kept per type (PLAN.md 8.3). */
public enum ENotificationType {
    ORDER_UPDATE, RETURN_UPDATE, DISPUTE_UPDATE, LISTING_MODERATION, ACCOUNT, CHAT
}
