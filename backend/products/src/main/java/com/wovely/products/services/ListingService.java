package com.wovely.products.services;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.products.clients.AuditClient;
import com.wovely.common.media.MediaClient;
import com.wovely.products.models.ListingImage;
import com.wovely.products.models.Product;
import com.wovely.products.payload.ListingRequest;
import com.wovely.products.repository.ProductRepository;

/**
 * Writes to listings: create, seller edit, admin edit, moderation and archive.
 *
 * <p>Review rules (see {@code docs/diagrams/state/product-status.puml}):
 * <ul>
 *   <li>a new listing starts {@code PENDING};</li>
 *   <li>a seller edit of a {@code NEEDS_CHANGES} listing sends it back to {@code PENDING} (resubmission);</li>
 *   <li>a seller edit that changes what a buyer reads or sees — name, description, photos (incl. their
 *       order and alt text), category, materials — on an {@code APPROVED} listing sends it back to
 *       {@code PENDING}; price, stock, location and delivery edits stay live;</li>
 *   <li>{@code REJECTED} listings are final (409) and {@code ARCHIVED} ones are gone (404);</li>
 *   <li>admin edits never change the status.</li>
 * </ul>
 * Stock is owned by inventory (ADR 0001) and only changes through {@link StockService}.
 *
 * <p>Photos (PLAN.md 7.2) are media the actor uploaded for {@code LISTING}: new ones are attached through the
 * media service (all-or-nothing ownership check, IDOR guard) before the listing is saved, removed ones are released
 * and deleted after it is saved.
 */
@Service
public class ListingService {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String NEEDS_CHANGES = "NEEDS_CHANGES";

    public static final int MAX_IMAGES = 8;

    private final ProductRepository products;
    private final StockService stock;
    private final AuditClient audit;
    private final MediaClient media;

    public ListingService(ProductRepository products, StockService stock, AuditClient audit, MediaClient media) {
        this.products = products;
        this.stock = stock;
        this.audit = audit;
        this.media = media;
    }

    static String target(String productId) {
        return "listing:" + productId;
    }

    /** The seller is the caller; an admin may list on behalf of {@code sellerId}. */
    public Product create(ListingRequest r, JwtPrincipal caller) {
        String sellerId = caller.isAdmin() && r.sellerId() != null ? r.sellerId() : caller.userId();
        if (sellerId == null) {
            throw ApiException.forbidden("Token has no user id; please sign in again");
        }
        if (!caller.emailVerified()) { // PLAN.md 9.1, from the token's "ev" claim
            throw ApiException.forbidden("Confirm your email address before publishing listings");
        }
        if (r.name() == null || r.name().isBlank() || r.price() == null) {
            throw ApiException.badRequest("name and a non-negative price are required");
        }
        Product p = new Product();
        p.setSellerId(sellerId);
        p.setStatus(PENDING);
        p.setLocalPickup(false);
        p.setLowStockThreshold(Product.DEFAULT_LOW_STOCK_THRESHOLD);
        applyContent(p, r);
        applyDelivery(p, r);
        if (r.lowStockThreshold() != null) {
            p.setLowStockThreshold(r.lowStockThreshold());
        }
        int initialStock = r.stockQuantity() == null ? 0 : r.stockQuantity();
        p.setStockQuantity(initialStock);
        // the id is chosen up front so the photos can be attached to it before anything is stored
        p.setId(new org.bson.types.ObjectId().toHexString());
        ImageChange photos = applyImages(p, r, caller.userId());
        Product saved;
        try {
            saved = products.save(p);
        } catch (RuntimeException e) {
            media.release(photos.added(), target(p.getId()));
            throw e;
        }
        try {
            // a listing without a stock record can't be sold, so undo on failure
            return stock.register(saved, initialStock);
        } catch (RuntimeException e) {
            products.delete(saved);
            media.release(photos.added(), target(saved.getId()));
            throw e;
        }
    }

    /** Seller edit; may send the listing back to the approval queue (see class doc). */
    public Product updateBySeller(String sellerId, String productId, ListingRequest r) {
        return updateBySeller(sellerId, productId, r, sellerId);
    }

    /** {@code actorId}: who uploaded new photos — the seller, or an admin acting on the seller's listing. */
    public Product updateBySeller(String sellerId, String productId, ListingRequest r, String actorId) {
        Product p = products.findBySellerIdAndId(sellerId, productId)
            .filter(found -> !Product.ARCHIVED.equals(found.getStatus()))
            .orElseThrow(() -> ApiException.notFound("Product not found"));
        if (REJECTED.equals(p.getStatus())) {
            throw ApiException.conflict("This listing was rejected and can't be edited; create a new listing instead");
        }
        String before = p.getStatus();
        boolean contentChanged = applyContent(p, r);
        ImageChange photos = applyImages(p, r, actorId);
        contentChanged |= photos.changed();
        applyDelivery(p, r);
        if (NEEDS_CHANGES.equals(before) || (APPROVED.equals(before) && contentChanged)) {
            p.setStatus(PENDING);
        }
        Product saved = save(p, r, photos);
        if (!Objects.equals(before, saved.getStatus())) {
            audit.record("PRODUCT_RESUBMITTED", productId, before + " -> " + saved.getStatus() + " after a seller edit");
        }
        return saved;
    }

    /** Admin content edit (moderation): never changes the status, always audited. New photos are the admin's uploads. */
    public Product editByAdmin(String productId, ListingRequest r, JwtPrincipal admin) {
        Product p = products.findById(productId).orElseThrow(() -> ApiException.notFound("Product not found"));
        applyContent(p, r);
        ImageChange photos = applyImages(p, r, admin.userId());
        applyDelivery(p, r);
        Product saved = save(p, r, photos);
        audit.record("PRODUCT_EDIT_BY_ADMIN", productId, "Listing content edited by admin");
        return saved;
    }

    /** Admin decisions the seller is told about (PLAN.md 8.3). */
    static final java.util.Set<String> DECISIONS = java.util.Set.of(APPROVED, REJECTED, NEEDS_CHANGES);

    /** Queues a ListingModerated in the listing's own document, written by the same save as the decision. */
    private static void announceDecision(Product p, String reason) {
        String eventId = java.util.UUID.randomUUID().toString();
        String why = reason == null || reason.isBlank() ? null : reason.trim();
        p.getModerationOutbox().add(com.wovely.common.events.outbox.OutboxEvent.of(
                com.wovely.common.events.ListingModerated.EXCHANGE, com.wovely.common.events.ListingModerated.ROUTING_KEY,
                eventId, new com.wovely.common.events.ListingModerated(eventId, p.getId(), p.getName(), p.getSellerId(),
                        p.getStatus(), why, java.time.Instant.now())));
    }

    public Product moderate(String productId, String newStatus, String reason) {
        if (newStatus == null || !Product.STATUSES.contains(newStatus)) {
            throw ApiException.badRequest("status must be one of " + Product.STATUSES);
        }
        Product p = products.findById(productId).orElseThrow(() -> ApiException.notFound("Product not found"));
        String before = p.getStatus();
        p.setStatus(newStatus);
        if (DECISIONS.contains(newStatus) && !newStatus.equals(before)) {
            announceDecision(p, reason);
        }
        Product saved = products.save(p);
        stock.afterListingSaved(saved);
        audit.record("PRODUCT_STATUS", productId, before + " -> " + newStatus + (reason != null ? ", Reason: " + reason : ""));
        return saved;
    }

    /**
     * Soft delete: order history keeps resolving the product, it leaves the catalog and seller views,
     * its stock record is deactivated and checkout rejects it.
     */
    public void archive(String sellerId, String productId) {
        Product p = products.findBySellerIdAndId(sellerId, productId)
            .orElseThrow(() -> ApiException.notFound("Product not found"));
        p.setStatus(Product.ARCHIVED);
        products.save(p);
        stock.afterListingSaved(p);
    }

    private Product save(Product p, ListingRequest r, ImageChange photos) {
        if (r.lowStockThreshold() != null) {
            p.setLowStockThreshold(r.lowStockThreshold());
        }
        Product saved;
        try {
            saved = products.save(p);
        } catch (RuntimeException e) {
            media.release(photos.added(), target(p.getId()));
            throw e;
        }
        media.detachAndDelete(photos.removed(), target(saved.getId()));
        stock.afterListingSaved(saved);
        if (r.stockQuantity() != null) {
            return stock.setLevel(saved.getSellerId(), saved.getId(), r.stockQuantity());
        }
        return products.findById(saved.getId()).orElse(saved);
    }

    /** What a photo update did: media newly attached (to release if the save fails) and media to delete after. */
    record ImageChange(boolean changed, List<String> added, List<String> removed) {
        static final ImageChange NONE = new ImageChange(false, List.of(), List.of());
    }

    /**
     * Replaces the photo list when {@code images} is sent (null keeps it). New media is attached first, with the
     * actor as owner; it fails as a whole on someone else's photo (403), a non-listing photo (400) or one in use
     * elsewhere (409). The stored copy of existing photos is kept; only their order and alt text change.
     */
    ImageChange applyImages(Product p, ListingRequest r, String actorId) {
        if (r.images() == null) {
            return ImageChange.NONE;
        }
        if (r.images().size() > MAX_IMAGES) {
            throw ApiException.badRequest("at most " + MAX_IMAGES + " photos");
        }
        List<String> requested = r.images().stream().map(i -> i.mediaId().trim()).toList();
        if (requested.stream().distinct().count() != requested.size()) {
            throw ApiException.badRequest("The same photo is listed twice");
        }
        java.util.Map<String, ListingImage> current = new java.util.LinkedHashMap<>();
        p.getImages().forEach(img -> current.put(img.mediaId(), img));
        List<String> added = requested.stream().filter(id -> !current.containsKey(id)).toList();
        java.util.Map<String, com.wovely.common.events.MediaRef> attached = new java.util.HashMap<>();
        media.attach(actorId, "LISTING", added, target(p.getId())).forEach(ref -> attached.put(ref.id(), ref));

        List<ListingImage> next = new java.util.ArrayList<>();
        for (var img : r.images()) {
            String id = img.mediaId().trim();
            String alt = img.alt().trim();
            ListingImage existing = current.get(id);
            next.add(existing != null ? existing.withAlt(alt) : ListingImage.of(attached.get(id), alt));
        }
        List<String> removed = current.keySet().stream().filter(id -> !requested.contains(id)).toList();
        boolean changed = !next.equals(p.getImages());
        p.setImages(next);
        return new ImageChange(changed, added, removed);
    }

    /** Applies the reviewed fields; returns whether any of them changed. */
    static boolean applyContent(Product p, ListingRequest r) {
        if (r.name() != null && r.name().isBlank()) {
            throw ApiException.badRequest("name can't be blank");
        }
        if (r.imageUrl() != null) {
            throw ApiException.badRequest("imageUrl is read-only now: upload photos and send them as images");
        }
        boolean changed = false;
        changed |= set(r.name() == null ? null : r.name().trim(), p::getName, p::setName);
        changed |= setText(r.description(), p::getDescription, p::setDescription);
        changed |= setText(r.category(), p::getCategory, p::setCategory);
        changed |= setText(r.categoryPath(), p::getCategoryPath, p::setCategoryPath);
        changed |= set(r.materials() == null ? null : List.copyOf(r.materials()), p::getMaterials, p::setMaterials);
        return changed;
    }

    /** Fields that don't need a new review. */
    static void applyDelivery(Product p, ListingRequest r) {
        set(r.price() == null ? null : cents(r.price()), p::getPriceCents, p::setPriceCents);
        setText(r.city(), p::getCity, p::setCity);
        setText(r.region(), p::getRegion, p::setRegion);
        set(r.latitude(), p::getLatitude, p::setLatitude);
        set(r.longitude(), p::getLongitude, p::setLongitude);
        set(r.co2EmissionScore(), p::getCo2EmissionScore, p::setCo2EmissionScore);
        set(r.shippingMethod(), p::getShippingMethod, p::setShippingMethod);
        set(r.isHandmade(), p::getHandmade, p::setHandmade);
        set(r.localPickup(), p::getLocalPickup, p::setLocalPickup);
        p.refreshDeliveryEmission();
    }

    /** Text: null keeps the value, blank clears it; blank and missing count as the same value. */
    private static boolean setText(String value, Supplier<String> current, Consumer<String> setter) {
        if (value == null) {
            return false;
        }
        String next = value.isBlank() ? null : value.trim();
        String now = current.get() == null || current.get().isBlank() ? null : current.get();
        if (Objects.equals(next, now)) {
            return false;
        }
        setter.accept(next);
        return true;
    }

    private static long cents(java.math.BigDecimal amount) {
        try {
            return com.wovely.common.money.Money.centsOf(amount);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("price: " + e.getMessage());
        }
    }

    private static <T> boolean set(T value, Supplier<T> current, Consumer<T> setter) {
        if (value == null || Objects.equals(value, current.get())) {
            return false;
        }
        setter.accept(value);
        return true;
    }
}
