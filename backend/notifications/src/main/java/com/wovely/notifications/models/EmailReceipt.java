package com.wovely.notifications.models;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * "This email went out" (PLAN.md 8.3): id {@code <eventId>:<userId>}. Checked before sending, so a redelivered event
 * does not mail twice. Kept 30 days, far longer than any redelivery.
 */
@Document(collection = "email_receipts")
public class EmailReceipt {

    @Id
    private String id;
    @Indexed(expireAfter = "30d")
    private Instant sentAt;

    public EmailReceipt() {
    }

    public EmailReceipt(String id) {
        this.id = id;
        this.sentAt = Instant.now();
    }

    public static String idFor(String eventId, String userId) {
        return eventId + ":" + userId;
    }

    public String getId() { return id; }
    public Instant getSentAt() { return sentAt; }
}
