package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

import com.wovely.common.events.OrderStatusChanged;
import com.wovely.wovely.messaging.CoreOutboxRelay;
import com.wovely.wovely.models.ChatMessage;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.repository.ChatMessageRepository;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.support.AbstractMongoIT;

/**
 * PLAN.md 8.3: an event stored with its order (or chat message) reaches RabbitMQ with its id as message id, and leaves
 * the document once the broker has confirmed it. Real MongoDB and RabbitMQ.
 */
class CoreOutboxIT extends AbstractMongoIT {

    static final String QUEUE = "it.core-events";

    @Autowired OrderRepository orders;
    @Autowired ChatMessageRepository messages;
    @Autowired CoreOutboxRelay relay;
    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;

    @BeforeEach
    void bindATestQueue() {
        admin.declareExchange(new TopicExchange(OrderStatusChanged.EXCHANGE, true, false));
        Queue q = new Queue(QUEUE, true, false, false);
        admin.declareQueue(q);
        admin.declareBinding(BindingBuilder.bind(q).to(new TopicExchange(OrderStatusChanged.EXCHANGE)).with("#"));
        relay.publishPending(); // flush what other tests left
        admin.purgeQueue(QUEUE, false);
    }

    /** The message with this id; the scheduled relay may publish it before the test asks, so both paths count. */
    private Message awaitMessage(String messageId) {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            relay.publishPending();
            Message m = rabbit.receive(QUEUE, 200);
            if (m != null && messageId.equals(m.getMessageProperties().getMessageId())) {
                return m;
            }
        }
        throw new AssertionError("no message " + messageId + " on " + QUEUE);
    }

    /** Messages with this id that arrive within a second (other tests publish to the same exchange). */
    private int copiesOf(String messageId) {
        int copies = 0;
        long deadline = System.currentTimeMillis() + 1_000;
        while (System.currentTimeMillis() < deadline) {
            relay.publishPending();
            Message m = rabbit.receive(QUEUE, 100);
            if (m != null && messageId.equals(m.getMessageProperties().getMessageId())) {
                copies++;
            }
        }
        return copies;
    }

    @Test
    void orderStatusChangeIsPublishedOnceThenRemovedFromTheOrder() {
        Order order = new Order();
        order.setBuyerId("it-buyer");
        order.setSellerId("it-seller");
        order.setOrderNumber("ORD-IT-1");
        order.setStatus(EOrderStatus.PENDING);
        order.recordStatusChange(new OrderStatusChange(null, EOrderStatus.PENDING, new Date(), "BUYER", "it-buyer",
                null));
        String eventId = order.getOutbox().get(0).eventId();
        Order saved = orders.save(order);
        assertThat(orders.findById(saved.getId()).orElseThrow().getOutbox()).as("stored with the order").hasSize(1);

        Message m = awaitMessage(eventId);
        assertThat(m.getMessageProperties().getReceivedRoutingKey()).isEqualTo(OrderStatusChanged.ROUTING_KEY);
        assertThat(m.getMessageProperties().getContentType()).isEqualTo("application/json");
        String body = new String(m.getBody(), StandardCharsets.UTF_8);
        assertThat(body).contains("\"orderId\":\"" + saved.getId() + "\"").contains("\"to\":\"PENDING\"");
        assertThat(orders.findById(saved.getId()).orElseThrow().getOutbox()).as("removed after the confirm").isEmpty();

        assertThat(copiesOf(eventId)).as("published once").isZero();
    }

    @Test
    void chatMessageEventKeepsTheMessageAndClearsItsOutbox() {
        ChatMessage msg = new ChatMessage("it-a", "it-b", null, null, "Hello there");
        msg.setId(new org.bson.types.ObjectId().toHexString());
        String eventId = msg.getId() + ":sent";
        msg.getOutbox().add(com.wovely.common.events.outbox.OutboxEvent.of(
                com.wovely.common.events.MessageSent.EXCHANGE, com.wovely.common.events.MessageSent.ROUTING_KEY, eventId,
                new com.wovely.common.events.MessageSent(eventId, msg.getId(), "it-a", "ana", "it-b", null, "Hello there",
                        java.time.Instant.now())));
        messages.save(msg);

        Message m = awaitMessage(eventId);
        assertThat(m.getMessageProperties().getReceivedRoutingKey()).isEqualTo("chat.message-sent");
        ChatMessage after = messages.findById(msg.getId()).orElseThrow();
        assertThat(after.getContent()).isEqualTo("Hello there");
        assertThat(after.getOutbox()).isEmpty();
    }
}
