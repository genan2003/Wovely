package com.wovely.search.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import com.wovely.common.events.ProductChanged;
import com.wovely.common.events.StockChanged;
import com.wovely.search.index.ListingWriter;

/**
 * Feeds the listings index from products' and inventory's events (PLAN.md 8.2). Writes are version-guarded, so
 * redelivery is harmless. Malformed events go straight to the dead-letter queue; while OpenSearch is down the
 * listener retries with back-off (see {@code application.properties}) before giving up on a message. Anything that
 * ends in a DLQ is repaired by a reindex ({@code POST /api/admin/search/reindex}).
 */
@Component
public class IndexEventsListener {

    private static final Logger log = LoggerFactory.getLogger(IndexEventsListener.class);

    private final ListingWriter writer;
    private final com.wovely.search.photos.PhotoIndex photos;

    public IndexEventsListener(ListingWriter writer, com.wovely.search.photos.PhotoIndex photos) {
        this.writer = writer;
        this.photos = photos;
    }

    @RabbitListener(queues = SearchEventsConfig.PRODUCT_QUEUE)
    public void on(ProductChanged event) {
        if (event == null || event.productId() == null || event.productId().isBlank() || event.version() <= 0) {
            throw new AmqpRejectAndDontRequeueException("Malformed listing event: " + event);
        }
        writer.apply(event);
        photos.apply(event); // its photos for "find by photo" (PLAN.md 7.3)
        log.debug("Indexed listing {} v{} ({})", event.productId(), event.version(), event.status());
    }

    /** Features of a listing photo that were computed after the listing was indexed (PLAN.md 7.3). */
    @RabbitListener(queues = SearchEventsConfig.MEDIA_QUEUE)
    public void on(com.wovely.common.events.MediaAnalyzed event) {
        if (event == null || event.mediaId() == null || event.mediaId().isBlank()) {
            throw new AmqpRejectAndDontRequeueException("Malformed media event: " + event);
        }
        photos.apply(event);
    }

    @RabbitListener(queues = SearchEventsConfig.STOCK_QUEUE)
    public void on(StockChanged event) {
        if (event == null || event.productId() == null || event.productId().isBlank() || event.version() <= 0) {
            throw new AmqpRejectAndDontRequeueException("Malformed stock event: " + event);
        }
        writer.apply(event);
        log.debug("Indexed stock of {} v{} -> {}", event.productId(), event.version(), event.stockQuantity());
    }
}
