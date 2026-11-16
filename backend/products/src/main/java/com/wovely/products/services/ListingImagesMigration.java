package com.wovely.products.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.MediaRef;
import com.wovely.common.media.MediaClient;
import com.wovely.products.models.ListingImage;
import com.wovely.products.models.Product;
import com.wovely.products.repository.ProductRepository;

/**
 * One-off migration of free-text listing image URLs into media (PLAN.md 7.2): each external {@code imageUrl}
 * becomes the listing's first photo through {@code POST /internal/media/import} (allowlisted hosts, sanitised like
 * an upload), with the listing name as alt text. The URL is kept in {@code legacyImageUrl}.
 *
 * <p>Runs on a schedule until nothing is left, so it survives the media service starting later or being down:
 * a 5xx/unreachable media service is retried next round; a 4xx (host not allowed, not an image) is final and
 * recorded in {@code imageMigrationError}, so the listing shows the placeholder instead of being retried forever.
 * Idempotent: the media service returns the earlier copy for the same source and listing.
 */
@Component
@ConditionalOnProperty(name = "products.image-migration.enabled", havingValue = "true", matchIfMissing = true)
public class ListingImagesMigration {

    private static final Logger log = LoggerFactory.getLogger(ListingImagesMigration.class);
    static final int BATCH = 50;

    private final MongoTemplate mongo;
    private final ProductRepository products;
    private final MediaClient media;
    private final StockService stock;

    public ListingImagesMigration(MongoTemplate mongo, ProductRepository products, MediaClient media, StockService stock) {
        this.mongo = mongo;
        this.products = products;
        this.media = media;
        this.stock = stock;
    }

    @Scheduled(initialDelayString = "${products.image-migration.initial-delay-ms:20000}",
            fixedDelayString = "${products.image-migration.interval-ms:600000}")
    public int migrate() {
        List<Product> pending = mongo.find(Query.query(where("imageUrl").regex("^https?://", "i")).limit(BATCH),
                Product.class);
        int migrated = 0;
        for (Product p : pending) {
            String url = p.getExternalImageUrl();
            try {
                MediaRef ref = media.importFrom(p.getSellerId(), "LISTING", url, ListingService.target(p.getId()));
                List<ListingImage> images = new java.util.ArrayList<>();
                images.add(ListingImage.of(ref, altFor(p)));
                images.addAll(p.getImages());
                p.setImages(images);
                p.setLegacyImageUrl(url);
                p.setExternalImageUrl(null);
                Product saved = products.save(p);
                stock.afterListingSaved(saved); // inventory's copy of the details gets the new cover
                migrated++;
            } catch (ApiException e) {
                if (e.getStatus().is4xxClientError()) {
                    p.setLegacyImageUrl(url);
                    p.setExternalImageUrl(null);
                    p.setImageMigrationError(e.getStatus().value() + " " + e.getMessage());
                    products.save(p);
                    log.warn("Listing {}: image {} can't be migrated ({}); it shows the placeholder now",
                            p.getId(), url, e.getMessage());
                } else {
                    log.warn("Listing image migration paused, media unavailable ({}); next round retries", e.getMessage());
                    break;
                }
            }
        }
        if (migrated > 0) {
            log.info("Migrated {} listing image(s) into media", migrated);
        }
        return migrated;
    }

    private static String altFor(Product p) {
        String name = p.getName() == null || p.getName().isBlank() ? "Listing photo" : p.getName().trim();
        return name.length() > 200 ? name.substring(0, 200) : name;
    }
}
