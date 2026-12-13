package com.wovely.payments.messaging;

import java.time.Duration;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.wovely.common.events.DatabaseOutage;
import com.wovely.common.events.OrderInstructions;
import com.wovely.common.events.SettlementRequested;
import com.wovely.payments.services.LedgerService;

/**
 * Applies core's refunds and payouts (PLAN.md 8.4). The operation key makes redelivery harmless. A message that can't be
 * applied (unknown order, reused key) is retried a few times, then kept in the dead-letter queue.
 */
@Component
public class SettlementListener {

    private final LedgerService ledger;
    private final Duration pause;

    public SettlementListener(LedgerService ledger, @Value("${payments.database-retry:5s}") Duration pause) {
        this.ledger = ledger;
        this.pause = pause;
    }

    @RabbitListener(queues = OrderInstructions.SETTLEMENT_QUEUE)
    public void on(SettlementRequested m) {
        if (m == null || m.orderId() == null || m.action() == null || m.operationKey() == null
                || (m.action() == SettlementRequested.Action.REFUND_AMOUNT && m.amountCents() == null)) {
            throw new AmqpRejectAndDontRequeueException("Malformed instruction: " + m);
        }
        DatabaseOutage.waitOut(pause, () -> {
            switch (m.action()) {
                case RELEASE -> ledger.release(m.orderId());
                case REFUND_ALL -> ledger.refund(m.orderId(), m.operationKey(), null);
                case REFUND_AMOUNT -> ledger.refund(m.orderId(), m.operationKey(), m.amountCents());
            }
        });
    }
}
