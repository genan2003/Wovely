package com.wovely.products;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.MediaRef;
import com.wovely.common.media.MediaClient;
import com.wovely.products.clients.InventoryClient;
import com.wovely.products.services.ListingImagesMigration;
import com.wovely.products.support.AbstractMongoIT;

/** PLAN.md 7.2 against real MongoDB: legacy image URLs become the listing's first photo, once. */
@TestPropertySource(properties = { "products.image-migration.enabled=true",
        "products.image-migration.initial-delay-ms=3600000" }) // run by hand here, not by the scheduler
class ListingImagesMigrationIT extends AbstractMongoIT {

    @Autowired MongoTemplate mongo;
    @Autowired ListingImagesMigration migration;
    @Autowired MockMvc mvc;
    @MockitoBean MediaClient media;
    @MockitoBean InventoryClient inventory;

    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    /** The database is shared with other tests: any other legacy listing gets imported too. */
    @org.junit.jupiter.api.BeforeEach
    void anyImportSucceedsByDefault() {
        when(media.importFrom(anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(inv -> ref("m-" + Integer.toHexString(inv.getArgument(2, String.class).hashCode())));
    }

    private ObjectId legacyListing(String imageUrl) {
        ObjectId id = new ObjectId();
        mongo.getCollection("products").insertOne(new Document("_id", id).append("name", "Willow basket " + tag)
                .append("priceCents", 4250L).append("sellerId", "s-" + tag).append("status", "APPROVED")
                .append("imageUrl", imageUrl));
        return id;
    }

    private static MediaRef ref(String id) {
        return new MediaRef(id, "LISTING", "image/jpeg", 800, 600,
                Map.of("thumb", "/img/t/" + id, "card", "/img/c/" + id, "full", "/img/f/" + id));
    }

    private Document stored(ObjectId id) {
        return mongo.getCollection("products").find(new Document("_id", id)).first();
    }

    @Test
    void anExternalImageBecomesTheCoverPhotoAndTheUrlIsNeverServedAgain() throws Exception {
        String url = "https://images.unsplash.com/photo-" + tag;
        ObjectId id = legacyListing(url);
        when(media.importFrom("s-" + tag, "LISTING", url, "listing:" + id.toHexString())).thenReturn(ref("m-" + tag));

        assertThat(migration.migrate()).isGreaterThanOrEqualTo(1);

        Document doc = stored(id);
        assertThat(doc.get("imageUrl")).as("legacy field cleared").isNull();
        assertThat(doc.getString("legacyImageUrl")).isEqualTo(url);
        assertThat(doc.getList("images", Document.class)).singleElement().satisfies(img -> {
            assertThat(img.getString("mediaId")).isEqualTo("m-" + tag);
            assertThat(img.getString("alt")).isEqualTo("Willow basket " + tag);
        });
        mvc.perform(get("/api/products/" + id.toHexString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.imageUrl").value("/img/c/m-" + tag))
            .andExpect(jsonPath("$.images[0].urls.thumb").value("/img/t/m-" + tag))
            .andExpect(jsonPath("$.legacyImageUrl").doesNotExist())
            .andExpect(jsonPath("$.externalImageUrl").doesNotExist());
        // inventory's copy of the details gets the new cover
        verify(inventory).register(org.mockito.ArgumentMatchers.argThat(p -> id.toHexString().equals(p.getId())
            && ("/img/c/m-" + tag).equals(p.getImageUrl())), eq(0));

        // second round: nothing left to do for this listing
        migration.migrate();
        verify(media, org.mockito.Mockito.times(1)).importFrom(anyString(), anyString(), eq(url), anyString());
    }

    @Test
    void anImageThatCannotBeImportedIsRecordedNotRetried() {
        String url = "https://elsewhere.example/" + tag + ".jpg";
        ObjectId id = legacyListing(url);
        when(media.importFrom(anyString(), anyString(), eq(url), anyString()))
            .thenThrow(ApiException.badRequest("Images can only be imported over https from: images.unsplash.com"));

        migration.migrate();
        migration.migrate();

        Document doc = stored(id);
        assertThat(doc.get("imageUrl")).isNull();
        assertThat(doc.getString("legacyImageUrl")).isEqualTo(url);
        assertThat(doc.getString("imageMigrationError")).startsWith("400 ");
        verify(media, org.mockito.Mockito.times(1)).importFrom(anyString(), anyString(), eq(url), anyString());
    }

    @Test
    void anUnavailableMediaServiceLeavesTheListingForTheNextRound() {
        String url = "https://images.unsplash.com/later-" + tag;
        ObjectId id = legacyListing(url);
        when(media.importFrom(anyString(), anyString(), anyString(), anyString()))
            .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Photos can't be checked right now"));

        migration.migrate();

        assertThat(stored(id).getString("imageUrl")).isEqualTo(url);
        assertThat(stored(id).get("imageMigrationError")).isNull();
        verify(inventory, never()).register(org.mockito.ArgumentMatchers.argThat(p -> id.toHexString().equals(p.getId())), eq(0));
    }

    @Test
    void sameOriginOrMissingUrlsAreLeftAlone() {
        ObjectId none = legacyListing(null);
        migration.migrate();
        assertThat(stored(none).get("images")).isNull();
        verify(media, never()).importFrom(anyString(), anyString(), eq(null), anyString());
    }
}
