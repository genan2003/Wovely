package com.wovely.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

import com.wovely.common.events.OrderInstructions;
import com.wovely.common.events.StockReleaseRequested;
import com.wovely.common.events.StockReleaseRequested.Line;
import com.wovely.inventory.stock.StockLedger;
import com.wovely.inventory.support.AbstractMongoIT;

/** PLAN.md 8.4 — stock of cancelled and returned orders comes back over RabbitMQ, once. */
class StockReleaseListenerIT extends AbstractMongoIT {

    @Autowired RabbitTemplate rabbit;
    @Autowired StockLedger ledger;

    private final String seller = "s-" + UUID.randomUUID();
    private final String basket = "p-" + UUID.randomUUID();
    private final String rug = "p-" + UUID.randomUUID();
    private final String order = "o-" + UUID.randomUUID();

    private void send(String operation, Line... lines) {
        rabbit.convertAndSend(StockReleaseRequested.EXCHANGE, StockReleaseRequested.ROUTING_KEY,
                new StockReleaseRequested(UUID.randomUUID().toString(), operation, seller, List.of(lines), Instant.now()));
    }

    private int stock(String product) {
        return ledger.find(product, seller).orElseThrow().getStockQuantity();
    }

    @Test
    void everyLineComesBackOnceEvenWhenDeliveredTwice() {
        ledger.init(basket, seller, 1, 2, null);
        ledger.init(rug, seller, 4, 2, null);
        send("cancel:" + order, new Line(basket, 2), new Line(rug, 1));
        send("cancel:" + order, new Line(basket, 2), new Line(rug, 1));
        send("return:" + order, new Line(rug, 1)); // processed last: when it is done, so are the others
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(stock(rug)).isEqualTo(6));
        assertThat(stock(basket)).isEqualTo(3);
    }

    @Test
    void anUnknownProductDoesNotHoldUpTheOthersAndIsKeptForAPerson() {
        ledger.init(rug, seller, 4, 2, null);
        send("cancel:" + order, new Line("gone-" + order, 1), new Line(rug, 1));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Message dead = rabbit.receive(OrderInstructions.STOCK_RELEASE_QUEUE + ".dlq", 200);
            assertThat(dead).isNotNull();
            assertThat(new String(dead.getBody())).contains("gone-" + order);
        });
        assertThat(stock(rug)).as("repeated attempts count once").isEqualTo(5);
    }
}
