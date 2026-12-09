package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.Date;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.observability.TraceContext;
import com.wovely.wovely.clients.InventoryClient;
import com.wovely.wovely.messaging.CoreOutboxRelay;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.support.AbstractMongoIT;

import io.opentelemetry.context.Scope;

/**
 * PLAN.md 10.1 — one trace from the request onwards: core's calls to inventory carry it, and so do the events core
 * publishes later from its outbox (real tracer, MongoDB and RabbitMQ). Gateway → service: {@code GatewayRoutingIT}.
 */
@AutoConfigureTracing
class TracePropagationIT extends AbstractMongoIT {

    static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    static final String PARENT_SPAN = "00f067aa0ba902b7";
    static final String TRACEPARENT = "00-" + TRACE + "-" + PARENT_SPAN + "-01";
    static final String QUEUE = "it.trace-events";

    @Autowired RestTemplate restTemplate;
    @Autowired MongoTemplate mongo;
    @Autowired OrderRepository orders;
    @Autowired CoreOutboxRelay relay;
    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;

    @BeforeEach
    void bindATestQueue() {
        admin.declareExchange(new TopicExchange(OrderStatusChanged.EXCHANGE, true, false));
        Queue q = new Queue(QUEUE, true, false, false);
        admin.declareQueue(q);
        admin.declareBinding(BindingBuilder.bind(q).to(new TopicExchange(OrderStatusChanged.EXCHANGE)).with("#"));
        relay.publishPending();
        admin.purgeQueue(QUEUE, false);
    }

    @Test
    void callsToInventoryContinueTheCurrentTrace() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("http://inventory/internal/inventory/stock/p-1/reserve"))
                .andExpect(header("traceparent", Matchers.matchesPattern("00-" + TRACE + "-[0-9a-f]{16}-01")))
                .andRespond(withSuccess("{\"stockQuantity\":3}", MediaType.APPLICATION_JSON));
        InventoryClient client = new InventoryClient(restTemplate, mongo, "http://inventory/internal/inventory");

        try (Scope ignored = TraceContext.parse(TRACEPARENT).makeCurrent()) {
            client.reserve("s-1", "p-1", 1);
        }
        server.verify();
    }

    @Test
    void anOutboxEventIsPublishedInTheTraceOfTheChange() {
        Order order = new Order();
        order.setBuyerId("it-buyer");
        order.setSellerId("it-seller");
        order.setOrderNumber("ORD-IT-TRACE");
        order.setStatus(EOrderStatus.PENDING);
        try (Scope ignored = TraceContext.parse(TRACEPARENT).makeCurrent()) {
            order.recordStatusChange(new OrderStatusChange(null, EOrderStatus.PENDING, new Date(), "BUYER", "it-buyer",
                    null));
        }
        String eventId = order.getOutbox().get(0).eventId();
        orders.save(order);

        Message m = awaitMessage(eventId);
        Object traceparent = m.getMessageProperties().getHeaders().get("traceparent");
        assertThat(traceparent).as("the publish joins the change's trace").asString()
                .startsWith("00-" + TRACE + "-").doesNotContain(PARENT_SPAN);
    }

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
}
