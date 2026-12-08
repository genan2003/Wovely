package com.wovely.products.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.wovely.common.error.ApiException;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.products.clients.AuditClient;
import com.wovely.products.models.EDeliveryEmission;
import com.wovely.products.models.Product;
import com.wovely.common.events.MediaRef;
import com.wovely.common.media.MediaClient;
import com.wovely.products.models.ListingImage;
import com.wovely.products.payload.ImageRequest;
import com.wovely.products.payload.ListingRequest;
import com.wovely.products.repository.ProductRepository;

/** Review rules for seller edits (docs/diagrams/state/product-status.puml). */
@ExtendWith(MockitoExtension.class)
class ListingServiceTest {

    static final String SELLER = "seller-1";

    @Mock ProductRepository products;
    @Mock StockService stock;
    @Mock MediaClient media;
    @Mock AuditClient audit;
    @InjectMocks ListingService service;

    Product listing;

    @BeforeEach
    void data() {
        listing = new Product();
        listing.setId("p-1");
        listing.setSellerId(SELLER);
        listing.setName("Blue mug");
        listing.setDescription("Wheel-thrown");
        listing.setPriceCents(8000L);
        listing.setImages(List.of(image("m-0", "Blue mug on a shelf")));
        listing.setCategory("Ceramics");
        listing.setMaterials(List.of("clay", "glaze"));
        listing.setLatitude(44.43);
        listing.setLongitude(26.10);
        listing.setLocalPickup(true);
        listing.setHandmade(true);
        listing.setStatus(ListingService.APPROVED);
        lenient().when(products.findBySellerIdAndId(SELLER, "p-1")).thenReturn(Optional.of(listing));
        lenient().when(products.findById("p-1")).thenReturn(Optional.of(listing));
        lenient().when(products.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));
        // media hands back a reference for every id it is asked to attach
        lenient().when(media.attach(anyString(), anyString(), any(), anyString())).thenAnswer(inv -> {
            List<String> ids = inv.getArgument(2);
            return ids.stream().map(id -> new MediaRef(id, "LISTING", "image/jpeg", 800, 600,
                Map.of("thumb", "/img/t/" + id, "card", "/img/c/" + id, "full", "/img/f/" + id))).toList();
        });
    }

    static ListingImage image(String id, String alt) {
        return new ListingImage(id, alt, 800, 600, Map.of("thumb", "/img/t/" + id, "card", "/img/c/" + id, "full", "/img/f/" + id));
    }

    static ListingRequest withImages(ImageRequest... images) {
        return new ListingRequest(null, null, null, null, null, List.of(images), null, null, null, null, null, null, null, null,
            null, null, null, null, null);
    }

    static ImageRequest img(String id, String alt) {
        return new ImageRequest(id, alt);
    }

    static ListingRequest req() {
        return new ListingRequest(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    }

    static ListingRequest named(String name) {
        return new ListingRequest(name, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    }

    static ListingRequest namedAndPriced(String name, double price) {
        return new ListingRequest(name, null, java.math.BigDecimal.valueOf(price), null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    }

    static ListingRequest priced(double price) {
        return new ListingRequest(null, null, java.math.BigDecimal.valueOf(price), null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    }

    // ------------------------------------------------------------------ review rules

    @Test
    void contentEditOfApprovedListingGoesBackToReviewAndIsAudited() {
        Product saved = service.updateBySeller(SELLER, "p-1", named("Indigo mug"));
        assertThat(saved.getStatus()).isEqualTo(ListingService.PENDING);
        assertThat(saved.getName()).isEqualTo("Indigo mug");
        verify(audit).record(eq("PRODUCT_RESUBMITTED"), eq("p-1"), eq("APPROVED -> PENDING after a seller edit"));
    }

    @Test
    void priceOnlyEditOfApprovedListingStaysLive() {
        Product saved = service.updateBySeller(SELLER, "p-1", priced(95.0));
        assertThat(saved.getStatus()).isEqualTo(ListingService.APPROVED);
        assertThat(saved.getPriceCents()).isEqualTo(9500L);
        verify(audit, never()).record(anyString(), anyString(), anyString());
    }

    @Test
    void resendingTheSameContentIsNotAChange() {
        // the SPA always sends the whole form; unchanged values must not trigger a review
        ListingRequest same = new ListingRequest("Blue mug", "Wheel-thrown", new java.math.BigDecimal("80.00"), null, null, null, "Ceramics", null,
            List.of("clay", "glaze"), null, null, null, null, null, null, true, null, 4, null);
        when(stock.setLevel(SELLER, "p-1", 4)).thenReturn(listing);
        assertThat(service.updateBySeller(SELLER, "p-1", same).getStatus()).isEqualTo(ListingService.APPROVED);
    }

    @Test
    void emptyFormFieldsForMissingValuesAreNotAChange() {
        // the SPA sends '' for an empty description/image; the stored value is null
        listing.setDescription(null);
        listing.setCategoryPath(null);
        ListingRequest r = new ListingRequest("Blue mug", "", null, null, null, null, "Ceramics", "  ", null, "", null,
            null, null, null, null, null, null, null, null);
        assertThat(service.updateBySeller(SELLER, "p-1", r).getStatus()).isEqualTo(ListingService.APPROVED);
        assertThat(listing.getDescription()).isNull();
    }

    @Test
    void blankTextClearsAValue() {
        ListingRequest r = new ListingRequest(null, " ", null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null);
        Product saved = service.updateBySeller(SELLER, "p-1", r);
        assertThat(saved.getDescription()).isNull();
        assertThat(saved.getStatus()).isEqualTo(ListingService.PENDING); // removing the description is a content change
    }

    @Test
    void anyEditOfANeedsChangesListingResubmitsIt() {
        listing.setStatus(ListingService.NEEDS_CHANGES);
        assertThat(service.updateBySeller(SELLER, "p-1", priced(70.0)).getStatus()).isEqualTo(ListingService.PENDING);
        verify(audit).record(eq("PRODUCT_RESUBMITTED"), eq("p-1"), eq("NEEDS_CHANGES -> PENDING after a seller edit"));
    }

    @Test
    void pendingListingStaysPendingWithoutANewAuditEntry() {
        listing.setStatus(ListingService.PENDING);
        assertThat(service.updateBySeller(SELLER, "p-1", named("Other")).getStatus()).isEqualTo(ListingService.PENDING);
        verify(audit, never()).record(anyString(), anyString(), anyString());
    }

    @Test
    void rejectedListingsAreFinal() {
        listing.setStatus(ListingService.REJECTED);
        assertThatThrownBy(() -> service.updateBySeller(SELLER, "p-1", named("Try again")))
            .isInstanceOf(ApiException.class).extracting("status").hasToString("409 CONFLICT");
        verify(products, never()).save(any());
    }

    @Test
    void archivedListingsAreGone() {
        listing.setStatus(Product.ARCHIVED);
        assertThatThrownBy(() -> service.updateBySeller(SELLER, "p-1", named("Back")))
            .isInstanceOf(ApiException.class).extracting("status").hasToString("404 NOT_FOUND");
    }

    @Test
    void otherSellersListingIs404() {
        when(products.findBySellerIdAndId("seller-2", "p-1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateBySeller("seller-2", "p-1", named("Mine now")))
            .isInstanceOf(ApiException.class).extracting("status").hasToString("404 NOT_FOUND");
    }

    @Test
    void blankNameIs400() {
        assertThatThrownBy(() -> service.updateBySeller(SELLER, "p-1", named("  ")))
            .isInstanceOf(ApiException.class).extracting("status").hasToString("400 BAD_REQUEST");
    }

    @ParameterizedTest
    @ValueSource(strings = { "APPROVED", "NEEDS_CHANGES", "PENDING", "REJECTED" })
    void adminEditsNeverChangeTheStatus(String status) {
        listing.setStatus(status);
        assertThat(service.editByAdmin("p-1", named("Cleaned up title"), ADMIN_PRINCIPAL).getStatus()).isEqualTo(status);
        verify(audit).record("PRODUCT_EDIT_BY_ADMIN", "p-1", "Listing content edited by admin");
    }

    // ------------------------------------------------------------------ partial edits keep data

    @Test
    void fieldsMissingFromTheRequestKeepTheirValue() {
        // regression: the seller form never sends materials, coordinates or localPickup; they were wiped
        service.updateBySeller(SELLER, "p-1", priced(90.0));
        assertThat(listing.getMaterials()).containsExactly("clay", "glaze");
        assertThat(listing.getLatitude()).isEqualTo(44.43);
        assertThat(listing.getLongitude()).isEqualTo(26.10);
        assertThat(listing.getLocalPickup()).isTrue();
        assertThat(listing.getHandmade()).isTrue();
        assertThat(listing.getDeliveryEmission()).isEqualTo(EDeliveryEmission.ZERO);
        verify(stock, never()).setLevel(anyString(), anyString(), anyInt());
    }

    @Test
    void stockInAnEditIsForwardedToInventory() {
        ListingRequest r = new ListingRequest(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, 12, 3);
        when(stock.setLevel(SELLER, "p-1", 12)).thenReturn(listing);
        service.updateBySeller(SELLER, "p-1", r);
        assertThat(listing.getLowStockThreshold()).isEqualTo(3);
        verify(stock).afterListingSaved(listing);
        verify(stock).setLevel(SELLER, "p-1", 12);
    }

    // ------------------------------------------------------------------ create, moderate, archive

    @Test
    void sellerCreatesAPendingListingForThemselves() {
        ListingRequest r = new ListingRequest("Scarf", null, new java.math.BigDecimal("120"), "seller-2", null, null, null, null, null, null, null, null,
            null, null, null, null, null, 3, null);
        when(stock.register(any(Product.class), eq(3))).thenAnswer(inv -> inv.getArgument(0));
        Product created = service.create(r, new JwtPrincipal(SELLER, "seller", List.of("ROLE_SELLER")));
        assertThat(created.getSellerId()).isEqualTo(SELLER); // a seller can't list for someone else
        assertThat(created.getStatus()).isEqualTo(ListingService.PENDING);
        assertThat(created.getLowStockThreshold()).isEqualTo(Product.DEFAULT_LOW_STOCK_THRESHOLD);
        assertThat(created.getLocalPickup()).isFalse();
    }

    @Test
    void adminMayCreateOnBehalfOfASeller() {
        ListingRequest r = new ListingRequest("Scarf", null, new java.math.BigDecimal("120"), "seller-2", null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null);
        when(stock.register(any(Product.class), eq(0))).thenAnswer(inv -> inv.getArgument(0));
        assertThat(service.create(r, new JwtPrincipal("admin-1", "admin", List.of("ROLE_ADMIN"))).getSellerId())
            .isEqualTo("seller-2");
    }

    @Test
    void createIsUndoneWhenInventoryFails() {
        when(stock.register(any(Product.class), anyInt())).thenThrow(ApiException.conflict("down"));
        assertThatThrownBy(() -> service.create(namedAndPriced("Scarf", 1.0),
            new JwtPrincipal(SELLER, "seller", List.of("ROLE_SELLER")))).isInstanceOf(ApiException.class);
        verify(products).delete(any(Product.class));
    }

    @Test
    void createNeedsNameAndPrice() {
        JwtPrincipal seller = new JwtPrincipal(SELLER, "seller", List.of("ROLE_SELLER"));
        assertThatThrownBy(() -> service.create(named("Scarf"), seller)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.create(priced(5), seller)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.create(namedAndPriced("Scarf", 1.0), new JwtPrincipal(null, "old", List.of("ROLE_SELLER"))))
            .isInstanceOf(ApiException.class).extracting("status").hasToString("403 FORBIDDEN");
    }

    @Test
    void moderationValidatesTheStatusAndIsAudited() {
        assertThatThrownBy(() -> service.moderate("p-1", "MAYBE", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.moderate("p-1", null, null)).isInstanceOf(ApiException.class);
        listing.setStatus(ListingService.PENDING);
        assertThat(service.moderate("p-1", "NEEDS_CHANGES", "blurry photo").getStatus()).isEqualTo("NEEDS_CHANGES");
        verify(audit).record("PRODUCT_STATUS", "p-1", "PENDING -> NEEDS_CHANGES, Reason: blurry photo");
        verify(stock).afterListingSaved(listing);
    }

    @Test
    void aSellerWithAnUnconfirmedEmailCannotListYet() {
        JwtPrincipal unverified = new JwtPrincipal(SELLER, "seller", List.of("ROLE_SELLER"), false);
        assertThatThrownBy(() -> service.create(namedAndPriced("Scarf", 1.0), unverified))
            .isInstanceOf(ApiException.class).extracting("status").hasToString("403 FORBIDDEN");
        verify(products, never()).save(any());
    }

    @Test
    void aDecisionLeavesAListingModeratedForTheSeller() {
        listing.setStatus(ListingService.PENDING);
        Product saved = service.moderate("p-1", "REJECTED", "Blurry photos");

        assertThat(saved.getModerationOutbox()).hasSize(1);
        var e = saved.getModerationOutbox().get(0);
        assertThat(e.exchange()).isEqualTo(com.wovely.common.events.ListingModerated.EXCHANGE);
        assertThat(e.routingKey()).isEqualTo(com.wovely.common.events.ListingModerated.ROUTING_KEY);
        assertThat(e.payload()).contains("\"productId\":\"p-1\"").contains("\"status\":\"REJECTED\"")
                .contains("\"reason\":\"Blurry photos\"").contains("\"sellerId\":\"" + listing.getSellerId() + "\"");
    }

    @Test
    void settingTheSameStatusOrAStatusThatIsNoDecisionAnnouncesNothing() {
        listing.setStatus(ListingService.APPROVED);
        assertThat(service.moderate("p-1", "APPROVED", null).getModerationOutbox()).isEmpty();
        assertThat(service.moderate("p-1", "PENDING", null).getModerationOutbox()).isEmpty();
    }

    @Test
    void moderatingAnUnknownListingIs404() {
        when(products.findById("nope")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.moderate("nope", "APPROVED", null))
            .isInstanceOf(ApiException.class).extracting("status").hasToString("404 NOT_FOUND");
    }

    @Test
    void archiveIsASoftDeleteThatDeactivatesStock() {
        service.archive(SELLER, "p-1");
        assertThat(listing.getStatus()).isEqualTo(Product.ARCHIVED);
        verify(stock).afterListingSaved(listing);
        verify(products, never()).delete(any());
    }

    // ------------------------------------------------------------------ photos (PLAN.md 7.2)

    static final JwtPrincipal ADMIN_PRINCIPAL = new JwtPrincipal("admin-1", "admin", List.of("ROLE_ADMIN"));

    @Test
    void newPhotosAreAttachedAsTheActorsOwnAndOrderedAsSent() {
        Product saved = service.updateBySeller(SELLER, "p-1",
            withImages(img("m-0", "Blue mug on a shelf"), img("m-1", "Mug from above")));

        verify(media).attach(SELLER, "LISTING", List.of("m-1"), "listing:p-1");
        assertThat(saved.getImages()).extracting(ListingImage::mediaId).containsExactly("m-0", "m-1");
        assertThat(saved.getImages().get(1).alt()).isEqualTo("Mug from above");
        assertThat(saved.getImageUrl()).isEqualTo("/img/c/m-0"); // cover alias
    }

    @Test
    void reorderingMakesANewCoverAndGoesBackToReview() {
        listing.setImages(List.of(image("m-0", "a"), image("m-1", "b")));
        Product saved = service.updateBySeller(SELLER, "p-1", withImages(img("m-1", "b"), img("m-0", "a")));

        assertThat(saved.getImageUrl()).isEqualTo("/img/c/m-1");
        assertThat(saved.getStatus()).isEqualTo(ListingService.PENDING);
        verify(media).attach(SELLER, "LISTING", List.of(), "listing:p-1");
    }

    @Test
    void changingOnlyTheAltTextIsAContentChange() {
        Product saved = service.updateBySeller(SELLER, "p-1", withImages(img("m-0", "Blue stoneware mug")));
        assertThat(saved.getImages().get(0).alt()).isEqualTo("Blue stoneware mug");
        assertThat(saved.getStatus()).isEqualTo(ListingService.PENDING);
    }

    @Test
    void sendingTheSamePhotosIsNotAChange() {
        Product saved = service.updateBySeller(SELLER, "p-1", withImages(img("m-0", "Blue mug on a shelf")));
        assertThat(saved.getStatus()).isEqualTo(ListingService.APPROVED);
        verify(media, never()).detachAndDelete(eq(List.of("m-0")), anyString());
    }

    @Test
    void removedPhotosAreReleasedAndDeletedAfterTheSave() {
        listing.setImages(List.of(image("m-0", "a"), image("m-1", "b")));
        service.updateBySeller(SELLER, "p-1", withImages(img("m-1", "b")));

        var order = org.mockito.Mockito.inOrder(products, media);
        order.verify(products).save(any(Product.class));
        order.verify(media).detachAndDelete(List.of("m-0"), "listing:p-1");
    }

    @Test
    void anEmptyListRemovesEveryPhoto() {
        Product saved = service.updateBySeller(SELLER, "p-1", withImages());
        assertThat(saved.getImages()).isEmpty();
        assertThat(saved.getImageUrl()).isNull();
        verify(media).detachAndDelete(List.of("m-0"), "listing:p-1");
    }

    @Test
    void omittingImagesKeepsThem() {
        Product saved = service.updateBySeller(SELLER, "p-1", priced(90.0));
        assertThat(saved.getImages()).extracting(ListingImage::mediaId).containsExactly("m-0");
        verify(media, never()).attach(anyString(), anyString(), any(), anyString());
    }

    @Test
    void someoneElsesPhotoIsRefusedAndNothingIsSaved() {
        when(media.attach(SELLER, "LISTING", List.of("m-9"), "listing:p-1"))
            .thenThrow(ApiException.forbidden("Photo m-9 belongs to someone else"));

        assertThatThrownBy(() -> service.updateBySeller(SELLER, "p-1", withImages(img("m-9", "x"))))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus().value()).isEqualTo(403));
        verify(products, never()).save(any());
    }

    @Test
    void theSamePhotoTwiceOrMoreThanEightAreRefused() {
        assertThatThrownBy(() -> service.updateBySeller(SELLER, "p-1", withImages(img("m-1", "a"), img("m-1", "a"))))
            .isInstanceOf(ApiException.class).hasMessage("The same photo is listed twice");
        ImageRequest[] nine = java.util.stream.IntStream.range(0, 9).mapToObj(i -> img("m-" + (i + 10), "x")).toArray(ImageRequest[]::new);
        assertThatThrownBy(() -> service.updateBySeller(SELLER, "p-1", withImages(nine)))
            .isInstanceOf(ApiException.class).hasMessage("at most 8 photos");
        verify(media, never()).attach(anyString(), anyString(), any(), anyString());
    }

    @Test
    void writingImageUrlIsRefused() {
        ListingRequest old = new ListingRequest(null, null, null, null, "https://x.test/a.jpg", null, null, null, null, null,
            null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.updateBySeller(SELLER, "p-1", old))
            .isInstanceOf(ApiException.class).hasMessageContaining("imageUrl is read-only");
    }

    @Test
    void anAdminEditAttachesTheAdminsUploads() {
        service.editByAdmin("p-1", withImages(img("m-0", "Blue mug on a shelf"), img("m-5", "Better light")), ADMIN_PRINCIPAL);
        verify(media).attach("admin-1", "LISTING", List.of("m-5"), "listing:p-1");
    }

    @Test
    void aNewListingAttachesItsPhotosToItsOwnIdBeforeSaving() {
        when(stock.register(any(Product.class), anyInt())).thenAnswer(inv -> inv.getArgument(0));
        ListingRequest r = new ListingRequest("Basket", null, new java.math.BigDecimal("42.50"), null, null,
            List.of(img("m-7", "Willow basket")), null, null, null, null, null, null, null, null, null, null, null, null, null);

        Product created = service.create(r, new JwtPrincipal(SELLER, "ana", List.of("ROLE_SELLER")));

        assertThat(created.getId()).hasSize(24);
        verify(media).attach(SELLER, "LISTING", List.of("m-7"), "listing:" + created.getId());
        assertThat(created.getImages()).extracting(ListingImage::alt).containsExactly("Willow basket");
    }

    @Test
    void aListingThatFailsToRegisterReleasesItsPhotosWithoutDeletingThem() {
        when(stock.register(any(Product.class), anyInt())).thenThrow(ApiException.conflict("inventory down"));
        ListingRequest r = new ListingRequest("Basket", null, new java.math.BigDecimal("42.50"), null, null,
            List.of(img("m-7", "Willow basket")), null, null, null, null, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.create(r, new JwtPrincipal(SELLER, "ana", List.of("ROLE_SELLER"))))
            .isInstanceOf(ApiException.class);
        verify(media).release(eq(List.of("m-7")), anyString());
        verify(media, never()).detachAndDelete(any(), anyString());
    }
}
