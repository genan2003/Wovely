package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.CatalogClient;
import com.wovely.wovely.services.OrderImageBackfill;
import com.wovely.wovely.support.AbstractMongoIT;

/** PLAN.md 7.2 against real MongoDB: order snapshots move from external URLs to the product's imported photo. */
@TestPropertySource(properties = { "wovely.order-image-backfill.enabled=true",
        "wovely.order-image-backfill.initial-delay-ms=3600000" })
class OrderImageBackfillIT extends AbstractMongoIT {

    @Autowired MongoTemplate mongo;
    @Autowired OrderImageBackfill backfill;
    @MockitoBean CatalogClient catalog;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    private ObjectId order(Document... items) {
        ObjectId id = new ObjectId();
        mongo.getCollection("orders").insertOne(new Document("_id", id).append("orderNumber", "WV-" + tag)
                .append("buyerId", "b-" + tag).append("status", "COMPLETED").append("items", List.of(items)));
        return id;
    }

    private static Document item(String productId, String imageUrl) {
        return new Document("productId", productId).append("productName", "Basket").append("quantity", 1)
                .append("priceCents", 4250L).append("imageUrl", imageUrl);
    }

    private static CatalogClient.ProductSnapshot product(String id, String imageUrl) {
        return new CatalogClient.ProductSnapshot(id, "Basket", 4250L, "s-1", imageUrl, "ARCHIVED", 0);
    }

    private List<Document> items(ObjectId id) {
        return mongo.getCollection("orders").find(new Document("_id", id)).first().getList("items", Document.class);
    }

    @Test
    void externalSnapshotsTakeTheImportedPhotoOthersStay() {
        String migrated = "p1-" + tag, pending = "p2-" + tag, gone = "p3-" + tag;
        when(catalog.getProduct(migrated)).thenReturn(product(migrated, "/img/sig/rs:fit:640:640/src"));
        when(catalog.getProduct(pending)).thenReturn(product(pending, null));
        when(catalog.getProduct(gone)).thenThrow(ApiException.badRequest("Product not found"));
        ObjectId id = order(item(migrated, "https://images.unsplash.com/a"), item(pending, "https://images.unsplash.com/b"),
                item(gone, "https://images.unsplash.com/c"), item("p4-" + tag, "/img/already/same-origin"));

        assertThat(backfill.run()).isGreaterThanOrEqualTo(1);

        List<Document> after = items(id);
        assertThat(after.get(0).getString("imageUrl")).isEqualTo("/img/sig/rs:fit:640:640/src");
        assertThat(after.get(1).getString("imageUrl")).as("product photo not imported yet").isEqualTo("https://images.unsplash.com/b");
        assertThat(after.get(2).getString("imageUrl")).isEqualTo("https://images.unsplash.com/c");
        assertThat(after.get(3).getString("imageUrl")).isEqualTo("/img/already/same-origin");
        assertThat(after.get(0).getLong("priceCents")).as("the rest of the item is untouched").isEqualTo(4250L);
    }

    @Test
    void theJobStopsAfterRoundsWithoutProgress() {
        String pending = "p5-" + tag;
        when(catalog.getProduct(pending)).thenReturn(product(pending, null));
        order(item(pending, "https://images.unsplash.com/d"));

        for (int i = 0; i < OrderImageBackfill.IDLE_ROUNDS; i++) {
            backfill.scheduled();
        }
        org.mockito.Mockito.clearInvocations(catalog);
        backfill.scheduled();
        org.mockito.Mockito.verifyNoInteractions(catalog);
    }
}
