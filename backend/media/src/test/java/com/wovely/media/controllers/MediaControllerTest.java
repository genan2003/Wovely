package com.wovely.media.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.MediaRef;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.media.payload.MediaResponse;
import com.wovely.media.payload.UploadTicket;
import com.wovely.media.services.MediaService;
import com.wovely.media.support.SecuredWebMvcTest;
import com.wovely.media.support.TestTokens;

/** PLAN.md 8.1 — the media API with the real security chain. */
@WebMvcTest({ MediaController.class, InternalMediaController.class })
class MediaControllerTest extends SecuredWebMvcTest {

    @MockitoBean MediaService media;
    @MockitoBean com.wovely.media.services.MediaAnalyzer analyzer;

    private static final String UPLOAD = "{\"purpose\":\"REVIEW\",\"contentType\":\"image/jpeg\",\"sizeBytes\":5000}";

    private static MediaResponse ready() {
        return new MediaResponse("m-1", "buyer-1", "REVIEW", "READY", "image/jpeg", 900L, 480, 640, null,
                Instant.parse("2026-11-16T10:00:00Z"), Map.of("thumb", "/img/sig/rs:fill:320:320/g:sm/src"));
    }

    @Test
    void anUploadTicketNeedsASignedInUser() throws Exception {
        mvc.perform(post("/api/media/uploads").contentType(MediaType.APPLICATION_JSON).content(UPLOAD))
            .andExpect(status().isUnauthorized());
        verify(media, never()).createUpload(any(), any());
    }

    @Test
    void anUploadTicketIs201WithThePresignedPut() throws Exception {
        when(media.createUpload(any(), any())).thenReturn(new UploadTicket("m-1",
                "http://localhost:4200/wovely-media/incoming/m-1?X-Amz-Signature=abc", "PUT",
                Map.of("Content-Type", "image/jpeg"), Instant.parse("2026-11-16T10:15:00Z"), Instant.parse("2026-11-16T11:00:00Z")));

        mvc.perform(post("/api/media/uploads").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content(UPLOAD))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").value("m-1"))
            .andExpect(jsonPath("$.method").value("PUT"))
            .andExpect(jsonPath("$.headers['Content-Type']").value("image/jpeg"))
            .andExpect(jsonPath("$.uploadUrl").value(org.hamcrest.Matchers.containsString("X-Amz-Signature")));
        verify(media).createUpload(any(), eq(new JwtPrincipal(TestTokens.BUYER_ID, "testuser", List.of("ROLE_USER"))));
    }

    @Test
    void invalidUploadRequestsAre400() throws Exception {
        for (String body : List.of("{}", "{\"purpose\":\"REVIEW\",\"contentType\":\"image/jpeg\",\"sizeBytes\":0}",
                "{\"purpose\":\"SELFIE\",\"contentType\":\"image/jpeg\",\"sizeBytes\":10}")) {
            mvc.perform(post("/api/media/uploads").header(AUTH, bearer(TestTokens.buyer()))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        }
        verify(media, never()).createUpload(any(), any());
    }

    @Test
    void aRejectedImageIs422WithTheReason() throws Exception {
        when(media.confirm(eq("m-1"), any())).thenThrow(new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Only JPEG, PNG and WebP images are accepted"));
        mvc.perform(post("/api/media/m-1/confirm").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.status").value(422))
            .andExpect(jsonPath("$.message").value("Only JPEG, PNG and WebP images are accepted"));
    }

    @Test
    void confirmingSomeoneElsesUploadIs403() throws Exception {
        when(media.confirm(eq("m-1"), any())).thenThrow(ApiException.forbidden("This upload belongs to someone else"));
        mvc.perform(post("/api/media/m-1/confirm").header(AUTH, bearer(TestTokens.otherBuyer())))
            .andExpect(status().isForbidden());
    }

    @Test
    void publicMediaCanBeReadWithoutSigningIn() throws Exception {
        when(media.get(eq("m-1"), isNull())).thenReturn(ready());
        mvc.perform(get("/api/media/m-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.urls.thumb").value(org.hamcrest.Matchers.startsWith("/img/")))
            .andExpect(jsonPath("$.rejectionReason").doesNotExist());
    }

    @Test
    void deletingNeedsASignedInUser() throws Exception {
        mvc.perform(delete("/api/media/m-1")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/media/m-1").header(AUTH, bearer(TestTokens.buyer()))).andExpect(status().isNoContent());
    }

    @Test
    void importAndDetachAreServiceOnly() throws Exception {
        mvc.perform(post("/internal/media/import").header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"ownerId\":\"seller-1\",\"purpose\":\"LISTING\",\"sourceUrl\":\"https://images.unsplash.com/x\",\"attachedTo\":\"listing:p\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/media/detach").header(INTERNAL_HEADER, INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[\"m-1\"],\"attachedTo\":\"listing:p\"}"))
            .andExpect(status().isNoContent());
    }

    // ------------------------------------------------------------------ /internal

    private static final String VERIFY = "{\"ownerId\":\"seller-1\",\"purpose\":\"LISTING\",\"ids\":[\"m-1\"],\"attachedTo\":\"listing:p-1\"}";

    @Test
    void attachNeedsTheServiceKeyNotAUserToken() throws Exception {
        mvc.perform(post("/internal/media/attach").contentType(MediaType.APPLICATION_JSON).content(VERIFY))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/media/attach").header(AUTH, bearer(TestTokens.admin()))
                .contentType(MediaType.APPLICATION_JSON).content(VERIFY))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/media/attach").header(INTERNAL_HEADER, "wrong")
                .contentType(MediaType.APPLICATION_JSON).content(VERIFY))
            .andExpect(status().isUnauthorized());
        verify(media, never()).attach(any());
    }

    @Test
    void attachWithTheServiceKeyReturnsReferences() throws Exception {
        when(media.attach(any())).thenReturn(List.of(new MediaRef("m-1", "LISTING", "image/jpeg", 480, 640, Map.of("card", "/img/s/c"))));
        mvc.perform(post("/internal/media/attach").header(INTERNAL_HEADER, INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON).content(VERIFY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value("m-1"))
            .andExpect(jsonPath("$[0].width").value(480))
            .andExpect(jsonPath("$[0].urls.card").value("/img/s/c"));
    }

    @Test
    void attachValidatesItsInput() throws Exception {
        mvc.perform(post("/internal/media/attach").header(INTERNAL_HEADER, INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ownerId\":\"s\",\"purpose\":\"LISTING\",\"ids\":[],\"attachedTo\":\"listing:p\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void featuresAndAnalysisAreInternalOnly() throws Exception {
        String ids = "{\"ids\":[\"m-1\"]}";
        mvc.perform(post("/internal/media/features").contentType(MediaType.APPLICATION_JSON).content(ids))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/media/features").header(AUTH, bearer(TestTokens.admin()))
                .contentType(MediaType.APPLICATION_JSON).content(ids))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/media/m-1/analyze").header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"ownerId\":\"seller-1\"}"))
            .andExpect(status().isForbidden());
        verify(analyzer, never()).features(any());
        verify(analyzer, never()).analyzeFor(any(), any());
    }

    @Test
    void featuresForSearch() throws Exception {
        when(analyzer.features(java.util.List.of("m-1"))).thenReturn(java.util.List.of(new com.wovely.common.media.MediaFeatures(
                "m-1", "seller-1", "LISTING", "listing:p-1", 7L, java.util.List.of(0.6f, 0.8f), "ViT-B-32/x")));
        mvc.perform(post("/internal/media/features").header(INTERNAL_HEADER, INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[\"m-1\"]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].phash").value(7))
            .andExpect(jsonPath("$[0].embedding.length()").value(2))
            .andExpect(jsonPath("$[0].attachedTo").value("listing:p-1"));
        mvc.perform(post("/internal/media/features").header(INTERNAL_HEADER, INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void analysingSomeoneElsesPhotoIs403() throws Exception {
        when(analyzer.analyzeFor("m-1", "seller-2")).thenThrow(ApiException.forbidden("This photo belongs to someone else"));
        mvc.perform(post("/internal/media/m-1/analyze").header(INTERNAL_HEADER, INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ownerId\":\"seller-2\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/media/m-1/analyze").header(INTERNAL_HEADER, INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ownerId\":\" \"}"))
            .andExpect(status().isBadRequest());
    }
}
