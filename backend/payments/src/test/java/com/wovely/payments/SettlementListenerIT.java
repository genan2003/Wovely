package com.wovely.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

import com.wovely.common.events.OrderInstructions;
import com.wovely.common.events.SettlementRequested;
import com.wovely.common.events.SettlementRequested.Action;
import com.wovely.payments.services.LedgerService;
import com.wovely.payments.support.AbstractPostgresIT;

/** PLAN.md 8.4 — core's refunds and payouts arrive over RabbitMQ, at least once, and are applied once. */
class SettlementListenerIT extends AbstractPostgresIT {

    @Autowired RabbitTemplate rabbit;
    @Autowired LedgerService ledger;

    private final String buyer = "b-" + UUID.randomUUID();
    private final String seller = "s-" + UUID.randomUUID();
    private final String order = "o-" + UUID.randomUUID();

    private void send(String key, Action action, Long cents) {
        rabbit.convertAndSend(SettlementRequested.EXCHANGE, SettlementRequested.ROUTING_KEY,
                new SettlementRequested(UUID.randomUUID().toString(), key, order, action, cents, Instant.now()));
    }

    private void paidOrder() {
        ledger.topUp(buyer, 3000, "test:" + UUID.randomUUID());
        ledger.hold(order, "ORD-1", buyer, seller, 3000);
    }

    private void awaitBalances(long buyerCents, long sellerCents) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(ledger.balanceCents(buyer)).isEqualTo(buyerCents);
            assertThat(ledger.balanceCents(seller)).isEqualTo(sellerCents);
        });
    }

    @Test
    void refundsAndPayoutsAreAppliedOnceEvenWhenDeliveredTwice() {
        paidOrder();
        for (int i = 0; i < 2; i++) {
            send("return:r-" + order, Action.REFUND_AMOUNT, 1000L);
            send("release:" + order, Action.RELEASE, null);
        }
        awaitBalances(1000, 2000);
        send("refund:" + order, Action.REFUND_ALL, null);
        send("refund:" + order, Action.REFUND_ALL, null);
        awaitBalances(3000, 0);
        assertThat(ledger.trialBalance().balanced()).isTrue();
    }

    @Test
    void anInstructionForAnUnknownOrderIsKeptForAPerson() {
        send("refund:" + order, Action.REFUND_ALL, null);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Message dead = rabbit.receive(OrderInstructions.SETTLEMENT_QUEUE + ".dlq", 200);
            assertThat(dead).isNotNull();
            assertThat(new String(dead.getBody())).contains(order);
        });
    }
}
