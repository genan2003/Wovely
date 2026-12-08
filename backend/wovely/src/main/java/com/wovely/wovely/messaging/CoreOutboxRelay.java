package com.wovely.wovely.messaging;

import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.common.events.outbox.EmbeddedOutboxRelay;
import com.wovely.wovely.models.ChatMessage;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.ReturnRequest;
import com.wovely.wovely.models.User;

/**
 * Publishes the events that orders, returns, users and chat messages carry in their {@code outbox} (PLAN.md 8.3).
 * Each document's events go out in order; a broker outage leaves them in place for the next round.
 */
@Component
public class CoreOutboxRelay {

    static final List<Class<?>> SOURCES = List.of(Order.class, ReturnRequest.class, User.class, ChatMessage.class);

    private final EmbeddedOutboxRelay relay;

    public CoreOutboxRelay(EmbeddedOutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${core.outbox.poll-ms:500}")
    public int publishPending() {
        int published = 0;
        for (Class<?> source : SOURCES) {
            published += relay.publishPending(source, "outbox");
        }
        return published;
    }
}
