package com.wovely.common.events;

import java.time.Instant;

/**
 * A chat message was sent (PLAN.md 8.3). The live chat push stays on core's STOMP; this event only feeds the inbox
 * and the email digest. {@code preview} is the start of the text, at most {@link #PREVIEW_LENGTH} characters.
 */
public record MessageSent(String eventId, String messageId, String senderId, String senderName, String receiverId,
        String productId, String preview, Instant occurredAt) {

    public static final String EXCHANGE = OrderStatusChanged.EXCHANGE;
    public static final String ROUTING_KEY = "chat.message-sent";
    public static final int PREVIEW_LENGTH = 140;

    /** The first {@link #PREVIEW_LENGTH} characters of {@code content}, with an ellipsis when cut. */
    public static String preview(String content) {
        if (content == null) {
            return "";
        }
        String text = content.strip();
        return text.length() <= PREVIEW_LENGTH ? text : text.substring(0, PREVIEW_LENGTH - 1) + "…";
    }
}
