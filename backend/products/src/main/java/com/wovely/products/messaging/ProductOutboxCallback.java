package com.wovely.products.messaging;

import java.util.concurrent.atomic.AtomicLong;

import org.springframework.data.mongodb.core.mapping.event.BeforeConvertCallback;
import org.springframework.stereotype.Component;

import com.wovely.products.models.Product;

/**
 * Marks every saved listing for the outbox (PLAN.md 8.2): a new {@code contentVersion} and {@code outboxPending}, set
 * on the entity before it is converted, so they are part of the same document write as the change itself. Covers
 * every {@code save} of a {@link Product}, whoever does it (listing writes, moderation, archive, migrations).
 *
 * <p>Versions come from a hybrid clock ({@link #nextVersion}): larger than the previous version <em>and</em> than any
 * version handed out before in this JVM, at least the current time in microseconds. Two concurrent saves of one
 * listing therefore never write the same version, so the relay never clears the flag of a write it has not sent.
 */
@Component
public class ProductOutboxCallback implements BeforeConvertCallback<Product> {

    private static final AtomicLong LAST = new AtomicLong();

    @Override
    public Product onBeforeConvert(Product product, String collection) {
        product.setContentVersion(nextVersion(product.getContentVersion()));
        product.setOutboxPending(true);
        return product;
    }

    /** A version above {@code previous}, unique in this JVM and close to the current time in microseconds. */
    public static long nextVersion(Long previous) {
        long floor = Math.max(previous == null ? 0 : previous + 1, System.currentTimeMillis() * 1000);
        return LAST.accumulateAndGet(floor, (last, f) -> Math.max(last + 1, f));
    }
}
