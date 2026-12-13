package com.wovely.payments.models;

import java.time.Instant;

/** One line of a user's wallet; {@code amountCents} is signed (+ in, − out). */
public record WalletLine(String id, String userId, EntryType type, long amountCents, long balanceAfterCents,
        String orderId, String description, Instant createdAt) {
}
