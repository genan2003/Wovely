package com.wovely.common.events;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;

/**
 * Queues of {@link SettlementRequested} and {@link StockReleaseRequested}. The receivers declare them, and core does too:
 * RabbitMQ drops a message that no queue wants, and these move money and stock. Messages that can't be applied end in
 * {@code <queue>.dlq} for a person to look at.
 */
public final class OrderInstructions {

    public static final String SETTLEMENT_QUEUE = "payments.settlement-requested";
    public static final String STOCK_RELEASE_QUEUE = "inventory.stock-release-requested";

    private OrderInstructions() {
    }

    public static Declarables settlements() {
        return queue(SETTLEMENT_QUEUE, SettlementRequested.ROUTING_KEY);
    }

    public static Declarables stockReleases() {
        return queue(STOCK_RELEASE_QUEUE, StockReleaseRequested.ROUTING_KEY);
    }

    private static Declarables queue(String name, String routingKey) {
        TopicExchange core = new TopicExchange(OrderStatusChanged.EXCHANGE, true, false);
        DirectExchange dlx = new DirectExchange(StockChanged.DLX, true, false);
        Queue queue = QueueBuilder.durable(name).quorum().deadLetterExchange(dlx.getName())
                .deadLetterRoutingKey(name + ".dlq").build();
        Queue dead = QueueBuilder.durable(name + ".dlq").quorum().build();
        return new Declarables(core, dlx, queue, dead, BindingBuilder.bind(queue).to(core).with(routingKey),
                BindingBuilder.bind(dead).to(dlx).with(dead.getName()));
    }
}
