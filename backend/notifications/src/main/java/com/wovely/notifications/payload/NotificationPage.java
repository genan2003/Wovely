package com.wovely.notifications.payload;

import java.util.List;

/** One page of the inbox, newest first, plus the unread count for the bell. */
public record NotificationPage(List<NotificationDto> items, int page, int size, long total, long unread) {
}
