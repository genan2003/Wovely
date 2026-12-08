package com.wovely.search.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.common.error.ApiException;
import com.wovely.search.photos.PhotoLookupService;
import com.wovely.search.support.SecuredWebMvcTest;
import com.wovely.search.support.TestTokens;

/** PLAN.md 7.3: who may look up by photo, and that the acting seller comes from the token, never the body. */
@WebMvcTest(PhotoLookupController.class)
class PhotoLookupControllerTest extends SecuredWebMvcTest {

    @MockitoBean PhotoLookupService lookup;

    static final String BODY = "{\"mediaId\":\"m-1\",\"sellerId\":\"seller-2\"}";

    @Test
    void aSellerLooksUpTheirOwnListings() throws Exception {
        when(lookup.lookup("m-1", TestTokens.SELLER_ID)).thenReturn(new PhotoLookupService.Result(
                PhotoLookupService.Method.EMBEDDING, List.of(new PhotoLookupService.Match("p-1", "Basket",
                        new BigDecimal("42.50"), 4_250, List.of(), 3, "APPROVED", 0.97))));
        mvc.perform(post("/api/search/photo-lookup").header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.method").value("EMBEDDING"))
            .andExpect(jsonPath("$.matches[0].productId").value("p-1"))
            .andExpect(jsonPath("$.matches[0].similarity").value(0.97))
            .andExpect(jsonPath("$.matches[0].price").value(42.50));
        verify(lookup).lookup("m-1", TestTokens.SELLER_ID); // a sellerId in the body is ignored
    }

    @Test
    void anonymousIs401AndBuyersOrAdminsAre403() throws Exception {
        mvc.perform(post("/api/search/photo-lookup").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/search/photo-lookup").header(AUTH, bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/search/photo-lookup").header(AUTH, bearer(TestTokens.admin()))
                .contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isForbidden());
        verify(lookup, never()).lookup(anyString(), anyString());
    }

    @Test
    void aMissingPhotoIdIs400() throws Exception {
        mvc.perform(post("/api/search/photo-lookup").header(AUTH, bearer(TestTokens.seller()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"mediaId\":\" \"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void someoneElsesPhotoIs403() throws Exception {
        when(lookup.lookup(any(), any())).thenThrow(ApiException.forbidden("This photo belongs to someone else"));
        mvc.perform(post("/api/search/photo-lookup").header(AUTH, bearer(TestTokens.otherSeller()))
                .contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.message").value("This photo belongs to someone else"));
    }
}
