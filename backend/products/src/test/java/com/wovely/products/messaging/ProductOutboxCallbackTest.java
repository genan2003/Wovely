package com.wovely.products.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.wovely.common.events.ProductChanged;
import com.wovely.products.models.EDeliveryEmission;
import com.wovely.products.models.ListingImage;
import com.wovely.products.models.Product;

/** PLAN.md 8.2: every saved listing gets a fresh, unique version and the outbox flag; the event mirrors the listing. */
class ProductOutboxCallbackTest {

    private final ProductOutboxCallback callback = new ProductOutboxCallback();

    @Test
    void everySaveRaisesTheVersionAndMarksTheOutbox() {
        Product p = new Product();
        callback.onBeforeConvert(p, "products");
        long first = p.getContentVersion();
        assertThat(p.getOutboxPending()).isTrue();
        p.setOutboxPending(false);
        callback.onBeforeConvert(p, "products");
        assertThat(p.getContentVersion()).isGreaterThan(first);
        assertThat(p.getOutboxPending()).isTrue();
    }

    @Test
    void versionIsAboveThePreviousOneEvenIfItIsAheadOfTheClock() {
        long future = System.currentTimeMillis() * 1000 + 10_000_000_000L;
        assertThat(ProductOutboxCallback.nextVersion(future)).isEqualTo(future + 1);
    }

    @Test
    void legacyVersionOneIsOvertakenByTheClock() {
        assertThat(ProductOutboxCallback.nextVersion(1L)).isGreaterThan(System.currentTimeMillis() * 1000 - 1_000_000);
    }

    @Test
    void concurrentSavesOfOneListingNeverShareAVersion() {
        Set<Long> seen = ConcurrentHashMap.newKeySet();
        IntStream.range(0, 10_000).parallel().forEach(i -> seen.add(ProductOutboxCallback.nextVersion(42L)));
        assertThat(seen).hasSize(10_000);
    }

    @Test
    void eventCarriesWhatBuyersSeeAndNoStock() {
        Product p = new Product("Wool pulover", "Hand-knitted", 15_000L, "seller-1", null, "Clothing",
                "Clothing > Women", List.of("wool"), "Sibiu", "Sibiu", 45.79, 24.15, "Low", "Bicycle courier", true, 3, 1);
        p.setId("6566f0c0a1b2c3d4e5f60718");
        p.setStatus("APPROVED");
        p.setContentVersion(77L);
        p.refreshDeliveryEmission();
        p.setImages(List.of(new ListingImage("m-1", "A grey jumper", 800, 1000, Map.of("card", "/img/c"))));

        ProductChanged e = ProductEventRelay.toEvent(p, new ProductEventRelay.Rating(4.5, 2));

        assertThat(e.productId()).isEqualTo(p.getId());
        assertThat(e.version()).isEqualTo(77L);
        assertThat(e.forSale()).isTrue();
        assertThat(e.deliveryEmission()).isEqualTo(EDeliveryEmission.ZERO.name());
        assertThat(e.priceCents()).isEqualTo(15_000L);
        assertThat(e.handmade()).isTrue();
        assertThat(e.cover().alt()).isEqualTo("A grey jumper");
        assertThat(e.cover().urls()).containsEntry("card", "/img/c");
        assertThat(e.ratingAverage()).isEqualTo(4.5);
        assertThat(e.reviewCount()).isEqualTo(2);
        assertThat(e.photoIds()).as("every photo, for find by photo (PLAN.md 7.3)").containsExactly("m-1");
        assertThat(e.listedAt()).isEqualTo(new org.bson.types.ObjectId(p.getId()).getDate().toInstant());
    }

    @Test
    void eventHasSafeDefaultsForSparseListings() {
        Product p = new Product();
        p.setId("not-an-object-id");
        p.setStatus("ARCHIVED");
        ProductChanged e = ProductEventRelay.toEvent(p, new ProductEventRelay.Rating(0, 0));
        assertThat(e.forSale()).isFalse();
        assertThat(e.cover()).isNull();
        assertThat(e.materials()).isEmpty();
        assertThat(e.listedAt()).isNull();
        assertThat(e.version()).isZero();
    }
}
