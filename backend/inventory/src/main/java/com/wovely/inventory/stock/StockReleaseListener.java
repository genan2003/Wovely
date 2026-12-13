package com.wovely.inventory.stock;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.DatabaseOutage;
import com.wovely.common.events.OrderInstructions;
import com.wovely.common.events.StockReleaseRequested;

/**
 * Takes back the stock of cancelled and returned orders (PLAN.md 8.4). Each line is its own operation, so a repeat
 * changes nothing and a line that can't be applied doesn't hold up the others; the message then ends in the dead-letter
 * queue.
 */
@Component
public class StockReleaseListener {

    private static final Logger log = LoggerFactory.getLogger(StockReleaseListener.class);

    private final StockLedger ledger;
    private final Duration pause;

    public StockReleaseListener(StockLedger ledger, @Value("${inventory.database-retry:5s}") Duration pause) {
        this.ledger = ledger;
        this.pause = pause;
    }

    @RabbitListener(queues = OrderInstructions.STOCK_RELEASE_QUEUE)
    public void on(StockReleaseRequested m) {
        if (m == null || m.operationId() == null || m.sellerId() == null || m.lines() == null) {
            throw new AmqpRejectAndDontRequeueException("Malformed instruction: " + m);
        }
        ApiException failed = null;
        for (StockReleaseRequested.Line line : m.lines()) {
            try {
                DatabaseOutage.waitOut(pause, () -> ledger.release(line.productId(), m.sellerId(), line.quantity(),
                        m.operationId() + ":" + line.productId()));
            } catch (ApiException e) {
                log.error("Could not release {} x{} for {}: {}", line.productId(), line.quantity(), m.operationId(),
                        e.getMessage());
                failed = e;
            }
        }
        if (failed != null) {
            throw failed;
        }
    }
}
