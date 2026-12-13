package com.wovely.notifications.messaging;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import com.wovely.common.events.DisputeChanged;
import com.wovely.common.events.ListingModerated;
import com.wovely.common.events.MessageSent;
import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.events.PenaltyApplied;
import com.wovely.common.events.ReturnStatusChanged;
import com.wovely.notifications.services.NotificationRouter;
import com.wovely.notifications.services.NotificationService;

/**
 * Turns events into notifications (PLAN.md 8.3). Delivery is idempotent per event id, so redelivery is harmless.
 * Malformed events go straight to the DLQ; failures (core or SMTP down) are retried with back-off, then dead-lettered.
 */
@Component
public class NotificationEventsListener {

    private final NotificationRouter router;
    private final NotificationService notifications;

    public NotificationEventsListener(NotificationRouter router, NotificationService notifications) {
        this.router = router;
        this.notifications = notifications;
    }

    @RabbitListener(queues = NotificationEventsConfig.ORDER_QUEUE)
    public void on(OrderStatusChanged e) {
        require(e == null ? null : e.eventId(), e != null && e.to() != null, e);
        notifications.deliver(e.eventId(), router.route(e));
    }

    @RabbitListener(queues = NotificationEventsConfig.RETURN_QUEUE)
    public void on(ReturnStatusChanged e) {
        require(e == null ? null : e.eventId(), e != null && e.to() != null, e);
        notifications.deliver(e.eventId(), router.route(e));
    }

    @RabbitListener(queues = NotificationEventsConfig.DISPUTE_QUEUE)
    public void on(DisputeChanged e) {
        require(e == null ? null : e.eventId(), e != null && e.kind() != null && e.orderId() != null, e);
        notifications.deliver(e.eventId(), router.route(e));
    }

    @RabbitListener(queues = NotificationEventsConfig.LISTING_QUEUE)
    public void on(ListingModerated e) {
        require(e == null ? null : e.eventId(), e != null && e.status() != null && e.sellerId() != null, e);
        notifications.deliver(e.eventId(), router.route(e));
    }

    @RabbitListener(queues = NotificationEventsConfig.PENALTY_QUEUE)
    public void on(PenaltyApplied e) {
        require(e == null ? null : e.eventId(), e != null && e.userId() != null && e.action() != null, e);
        notifications.deliver(e.eventId(), router.route(e));
    }

    @RabbitListener(queues = NotificationEventsConfig.CHAT_QUEUE)
    public void on(MessageSent e) {
        require(e == null ? null : e.eventId(), e != null && e.receiverId() != null, e);
        notifications.deliver(e.eventId(), router.route(e));
    }

    private static void require(String eventId, boolean complete, Object event) {
        if (eventId == null || eventId.isBlank() || !complete) {
            throw new AmqpRejectAndDontRequeueException("Malformed event: " + event);
        }
    }
}
