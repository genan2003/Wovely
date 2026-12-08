package com.wovely.wovely.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.wovely.models.SellerReview;
import com.wovely.wovely.models.User;
import com.wovely.wovely.repository.SellerReviewRepository;
import com.wovely.wovely.support.SecuredWebMvcTest;
import com.wovely.wovely.support.TestTokens;

/** PLAN.md 1.4 (profiles) and 1.7 (seller reviews bound to the caller). */
@WebMvcTest({ UserController.class, PublicUserController.class })
class ProfileAndSellerReviewTest extends SecuredWebMvcTest {

    @MockitoBean SellerReviewRepository sellerReviewRepository;
    @MockitoBean com.wovely.wovely.services.PurchaseVerificationService purchaseVerification;
    @MockitoBean com.wovely.common.media.MediaClient media;

    @Test
    void userCanReadAndUpdateOwnProfile() throws Exception {
        mvc.perform(get("/api/user/profile/" + TestTokens.BUYER_ID).header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value("testuser"))
            .andExpect(jsonPath("$.emailVerified").value(true)) // PLAN.md 9.1: accounts from before 9.1 count as verified
            .andExpect(jsonPath("$.password").doesNotExist());
        mvc.perform(put("/api/user/profile/" + TestTokens.BUYER_ID).header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"city\":\"Sibiu\"}"))
            .andExpect(status().isOk());
    }

    @Test
    void userCannotReadOrUpdateSomeoneElsesProfile() throws Exception {
        mvc.perform(get("/api/user/profile/" + TestTokens.SELLER_ID).header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isForbidden());
        mvc.perform(put("/api/user/profile/" + TestTokens.SELLER_ID).header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"makerStory\":\"pwned\"}"))
            .andExpect(status().isForbidden());
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void adminCanReadAnyProfile() throws Exception {
        mvc.perform(get("/api/user/profile/" + TestTokens.SELLER_ID).header(AUTH, bearer(TestTokens.admin())))
            .andExpect(status().isOk());
    }

    @Test
    void publicSellerProfileAndReviewsAreAnonymous() throws Exception {
        when(sellerReviewRepository.findBySellerId(TestTokens.SELLER_ID)).thenReturn(List.of());
        mvc.perform(get("/api/public/users/seller/" + TestTokens.SELLER_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").doesNotExist());
        mvc.perform(get("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews")).andExpect(status().isOk());
    }

    static final String REVIEW = """
        {"buyerId":"buyer-2","buyerName":"Fake","overallRating":5,"communicationRating":5,"shippingRating":5,"comment":"Great"}""";

    @Test
    void anonymousCannotPostSellerReview() throws Exception {
        mvc.perform(post("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews")
                .contentType(MediaType.APPLICATION_JSON).content(REVIEW))
            .andExpect(status().isUnauthorized());
        verify(sellerReviewRepository, never()).save(any());
    }

    @Test
    void sellerReviewAuthorComesFromToken() throws Exception {
        when(sellerReviewRepository.save(any(SellerReview.class))).thenAnswer(inv -> inv.getArgument(0));
        mvc.perform(post("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content(REVIEW))
            .andExpect(status().isOk());
        ArgumentCaptor<SellerReview> saved = ArgumentCaptor.forClass(SellerReview.class);
        verify(sellerReviewRepository).save(saved.capture());
        assertThat(saved.getValue().getBuyerId()).isEqualTo(TestTokens.BUYER_ID);
        assertThat(saved.getValue().getBuyerName()).isEqualTo("testuser");
        assertThat(saved.getValue().getSellerId()).isEqualTo(TestTokens.SELLER_ID);
    }

    @Test
    void sellerCannotReviewThemselvesAndRatingsAreBounded() throws Exception {
        mvc.perform(post("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews").header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON).content(REVIEW))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content(REVIEW.replace("\"overallRating\":5", "\"overallRating\":9")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void sellerReviewIsVerifiedOnlyWhenBuyerReceivedAnOrder() throws Exception {
        when(sellerReviewRepository.save(any(SellerReview.class))).thenAnswer(inv -> inv.getArgument(0));
        when(purchaseVerification.hasReceivedFromSeller(TestTokens.BUYER_ID, TestTokens.SELLER_ID)).thenReturn(true);
        mvc.perform(post("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content(REVIEW))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.verifiedPurchase").value(true));
    }

    @Test
    void clientCannotForgeVerifiedPurchase() throws Exception {
        when(sellerReviewRepository.save(any(SellerReview.class))).thenAnswer(inv -> inv.getArgument(0));
        when(purchaseVerification.hasReceivedFromSeller(TestTokens.OTHER_BUYER_ID, TestTokens.SELLER_ID)).thenReturn(false);
        String forged = REVIEW.replace("{", "{\"verifiedPurchase\":true,");
        mvc.perform(post("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews").header(AUTH, bearer(TestTokens.otherBuyer()))
                .contentType(MediaType.APPLICATION_JSON).content(forged))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.verifiedPurchase").value(false));
    }

    @Test
    void sellerReviewNeedsAllThreeRatingsInRange() throws Exception {
        for (String body : new String[] {
                "{\"overallRating\":5,\"communicationRating\":5}",
                "{\"overallRating\":6,\"communicationRating\":5,\"shippingRating\":5}",
                "{\"overallRating\":5,\"communicationRating\":5,\"shippingRating\":5,\"comment\":\"" + "x".repeat(2001) + "\"}" }) {
            mvc.perform(post("/api/public/users/seller/" + TestTokens.SELLER_ID + "/reviews").header(AUTH, bearer(TestTokens.buyer()))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        }
        verify(sellerReviewRepository, never()).save(any());
    }

    // ------------------------------------------------------------------ workshop photo (PLAN.md 7.2)

    private static com.wovely.common.events.MediaRef ref(String id) {
        return new com.wovely.common.events.MediaRef(id, "AVATAR", "image/jpeg", 640, 480,
            java.util.Map.of("thumb", "/img/t/" + id, "card", "/img/c/" + id, "full", "/img/f/" + id));
    }

    private static String workshop(String mediaId, String alt) {
        return "{\"workshopImage\":{\"mediaId\":\"" + mediaId + "\",\"alt\":\"" + alt + "\"}}";
    }

    @Test
    void aWorkshopPhotoIsTheMakersOwnUploadAndShowsOnTheirPublicProfile() throws Exception {
        when(media.attach(TestTokens.SELLER_ID, "AVATAR", List.of("m-1"), "user:" + TestTokens.SELLER_ID + ":workshop"))
            .thenReturn(List.of(ref("m-1")));

        mvc.perform(put("/api/user/profile/" + TestTokens.SELLER_ID).header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON).content(workshop("m-1", "Looms by the window")))
            .andExpect(status().isOk());

        User seller = users.get("seller");
        assertThat(seller.getWorkshopImage().alt()).isEqualTo("Looms by the window");
        mvc.perform(get("/api/public/users/seller/" + TestTokens.SELLER_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.workshopImageUrl").value("/img/c/m-1"))
            .andExpect(jsonPath("$.workshopImage.urls.thumb").value("/img/t/m-1"));
        seller.setWorkshopImage(null);
    }

    @Test
    void replacingTheWorkshopPhotoDeletesTheOldOne() throws Exception {
        User seller = users.get("seller");
        seller.setWorkshopImage(com.wovely.wovely.models.ProfileImage.of(ref("m-old"), "Old"));
        when(media.attach(any(), any(), any(), any())).thenReturn(List.of(ref("m-new")));

        mvc.perform(put("/api/user/profile/" + TestTokens.SELLER_ID).header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON).content(workshop("m-new", "New")))
            .andExpect(status().isOk());

        verify(media).detachAndDelete(List.of("m-old"), "user:" + TestTokens.SELLER_ID + ":workshop");
        seller.setWorkshopImage(null);
    }

    @Test
    void someoneElsesPhotoIsA403AndNothingChanges() throws Exception {
        when(media.attach(any(), any(), any(), any()))
            .thenThrow(com.wovely.common.error.ApiException.forbidden("Photo m-9 belongs to someone else"));

        mvc.perform(put("/api/user/profile/" + TestTokens.SELLER_ID).header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON).content(workshop("m-9", "x")))
            .andExpect(status().isForbidden());
        verify(userRepository, never()).save(any());
    }

    @Test
    void theOldUrlFieldAndMissingAltTextAreRefused() throws Exception {
        for (String body : List.of("{\"workshopImageUrl\":\"https://x.test/a.jpg\"}", workshop("m-1", " "),
                "{\"workshopImage\":{\"alt\":\"x\"}}", "{\"fullName\":42}")) {
            mvc.perform(put("/api/user/profile/" + TestTokens.SELLER_ID).header(AUTH, bearer(TestTokens.seller()))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        }
        verify(media, never()).attach(any(), any(), any(), any());
    }
}
