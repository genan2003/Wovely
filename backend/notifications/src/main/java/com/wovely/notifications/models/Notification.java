package com.wovely.notifications.models;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One inbox entry (PLAN.md 8.3). Text is rendered in the reader's language when it is created. The unique
 * {@code (eventId, userId)} index makes delivery idempotent: a redelivered event cannot add a second entry.
 */
@Document(collection = "notifications")
@CompoundIndex(name = "user_created", def = "{'userId': 1, 'createdAt': -1}")
@CompoundIndex(name = "event_user", def = "{'eventId': 1, 'userId': 1}", unique = true)
@CompoundIndex(name = "digest", def = "{'type': 1, 'read': 1, 'digestedAt': 1, 'createdAt': 1}")
public class Notification {

    @Id
    private String id;
    private String userId;
    private ENotificationType type;
    private String templateKey;
    private String title;
    private String body;
    /** SPA path to open, e.g. {@code /seller/orders}. */
    private String link;
    private boolean read;
    private Instant createdAt;
    private String eventId;
    /** When an unread chat entry went out in an email digest; {@code null} until then. */
    private Instant digestedAt;

    public Notification() {
    }

    public Notification(String userId, ENotificationType type, String templateKey, String title, String body,
            String link, String eventId) {
        this.userId = userId;
        this.type = type;
        this.templateKey = templateKey;
        this.title = title;
        this.body = body;
        this.link = link;
        this.eventId = eventId;
        this.createdAt = Instant.now();
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getUserId() { return userId; }
    public ENotificationType getType() { return type; }
    public String getTemplateKey() { return templateKey; }
    public String getTitle() { return title; }
    public String getBody() { return body; }
    public String getLink() { return link; }
    public boolean isRead() { return read; }
    public void setRead(boolean read) { this.read = read; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public String getEventId() { return eventId; }
    public Instant getDigestedAt() { return digestedAt; }
    public void setDigestedAt(Instant digestedAt) { this.digestedAt = digestedAt; }
}
