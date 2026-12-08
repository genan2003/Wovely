package com.wovely.search.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;

import com.wovely.common.events.ProductChanged;
import com.wovely.common.events.StockChanged;
import com.wovely.search.index.ListingWriter;

/** PLAN.md 8.2: malformed events go to the DLQ without touching the index; good ones are applied. */
class IndexEventsListenerTest {

    private final ListingWriter writer = mock(ListingWriter.class);
    private final com.wovely.search.photos.PhotoIndex photos = mock(com.wovely.search.photos.PhotoIndex.class);
    private final IndexEventsListener listener = new IndexEventsListener(writer, photos);

    private static ProductChanged product(String id, long version) {
        return new ProductChanged(id, "s", version, "APPROVED", "n", null, null, null, List.of(), null, null, null,
                null, null, false, false, 1, null, 0, 0, null, Instant.now());
    }

    @Test
    void validEventsAreApplied() {
        ProductChanged p = product("p-1", 2);
        StockChanged s = new StockChanged("p-1", "s", 3, 5, true, 4, Instant.now());
        listener.on(p);
        listener.on(s);
        verify(writer).apply(p);
        verify(photos).apply(p);
        verify(writer).apply(s);
        com.wovely.common.events.MediaAnalyzed m = new com.wovely.common.events.MediaAnalyzed("m-1", "s", "listing:p-1", true, Instant.now());
        listener.on(m);
        verify(photos).apply(m);
    }

    @Test
    void malformedEventsAreRejectedWithoutRequeue() {
        assertThatThrownBy(() -> listener.on(product(" ", 2))).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.on(product("p-1", 0))).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.on((ProductChanged) null)).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.on(new StockChanged(null, "s", 1, 1, true, 1, Instant.now())))
            .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.on(new com.wovely.common.events.MediaAnalyzed(" ", "s", null, false, Instant.now())))
            .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        verify(writer, never()).apply(any(ProductChanged.class));
        verify(photos, never()).apply(any(com.wovely.common.events.MediaAnalyzed.class));
        verify(writer, never()).apply(any(StockChanged.class));
    }
}
