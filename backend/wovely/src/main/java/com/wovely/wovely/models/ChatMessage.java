package com.wovely.wovely.models;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import java.time.LocalDateTime;

@Document(collection = "chat_messages")
@org.springframework.data.mongodb.core.index.CompoundIndex(name = "sender_ts", def = "{'senderId': 1, 'timestamp': -1}")
@org.springframework.data.mongodb.core.index.CompoundIndex(name = "receiver_ts", def = "{'receiverId': 1, 'timestamp': -1}")
public class ChatMessage {
    @Id
    private String id;

    /** Notification events written with this document and published by the outbox relay (PLAN.md 8.3, ADR 0009). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private java.util.List<com.wovely.common.events.outbox.OutboxEvent> outbox = new java.util.ArrayList<>();
    private String senderId;
    private String receiverId;
    private String productId;
    private String productThumbnail;
    private String content;
    private LocalDateTime timestamp;
    private boolean isRead;

    public ChatMessage() {
        this.timestamp = LocalDateTime.now();
        this.isRead = false;
    }

    public ChatMessage(String senderId, String receiverId, String productId, String productThumbnail, String content) {
        this.senderId = senderId;
        this.receiverId = receiverId;
        this.productId = productId;
        this.productThumbnail = productThumbnail;
        this.content = content;
        this.timestamp = LocalDateTime.now();
        this.isRead = false;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getSenderId() {
        return senderId;
    }

    public void setSenderId(String senderId) {
        this.senderId = senderId;
    }

    public String getReceiverId() {
        return receiverId;
    }

    public void setReceiverId(String receiverId) {
        this.receiverId = receiverId;
    }

    public String getProductId() {
        return productId;
    }

    public void setProductId(String productId) {
        this.productId = productId;
    }

    public String getProductThumbnail() {
        return productThumbnail;
    }

    public void setProductThumbnail(String productThumbnail) {
        this.productThumbnail = productThumbnail;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(LocalDateTime timestamp) {
        this.timestamp = timestamp;
    }

    public boolean isRead() {
        return isRead;
    }

    public void setRead(boolean read) {
        isRead = read;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public java.util.List<com.wovely.common.events.outbox.OutboxEvent> getOutbox() {
        if (outbox == null) {
            outbox = new java.util.ArrayList<>();
        }
        return outbox;
    }

    public void setOutbox(java.util.List<com.wovely.common.events.outbox.OutboxEvent> outbox) {
        this.outbox = outbox == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(outbox);
    }
}
