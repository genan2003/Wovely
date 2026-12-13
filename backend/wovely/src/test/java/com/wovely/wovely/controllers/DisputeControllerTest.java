package com.wovely.wovely.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.models.Dispute;
import com.wovely.wovely.models.DisputeMessage;
import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EDisputeState;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.payload.response.DisputeView;
import com.wovely.wovely.services.DisputeService;
import com.wovely.wovely.services.DisputeService.DisputePage;
import com.wovely.wovely.services.OrderStatusPolicy.Actor;
import com.wovely.wovely.support.Orders;
import com.wovely.wovely.support.SecuredWebMvcTest;
import com.wovely.wovely.support.TestTokens;

/** PLAN.md 9.2 — validation, roles and the shape of the answers; ownership and effects are in DisputeIT. */
@WebMvcTest({ DisputeController.class, DisputeAdminController.class })
class DisputeControllerTest extends SecuredWebMvcTest {

    private static final String URL = "/api/orders/o-1/dispute";

    @MockitoBean DisputeService disputes;

    private static DisputeView view(Actor viewer, EDisputeState state) {
        Order o = Orders.order("o-1", "buyer-1", "seller-1", EOrderStatus.DISPUTED);
        Dispute d = new Dispute();
        d.setState(state);
        d.setReason(EDisputeReason.NOT_AS_DESCRIBED);
        d.setOpenedBy("BUYER");
        d.setOpenedAt(new Date());
        d.setDecidedBy("admin-1");
        d.getMessages().add(new DisputeMessage("buyer-1", "BUYER", new Date(), "Wrong colour", null));
        d.getMessages().add(new DisputeMessage("admin-1", "ADMIN", new Date(), "We are looking into it", null));
        o.setDispute(d);
        return DisputeView.of(o, viewer, 2000);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder r, String token, String body) {
        return r.header(AUTH, bearer(token)).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void openingAnswersTheThreadWithWhatTheBuyerCanDo() throws Exception {
        when(disputes.open("o-1", EDisputeReason.NOT_AS_DESCRIBED, "Wrong colour", null)).thenReturn(view(Actor.BUYER, EDisputeState.OPEN));
        mvc.perform(json(post(URL), TestTokens.buyer(), "{\"reason\":\"NOT_AS_DESCRIBED\",\"text\":\"Wrong colour\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.state").value("OPEN"))
            .andExpect(jsonPath("$.refundableAmount").value(20.0))
            .andExpect(jsonPath("$.messages[0].authorName").value("testuser"))
            .andExpect(jsonPath("$.messages[1].authorName").value("Wovely"))
            .andExpect(jsonPath("$.messages[1].authorId").doesNotExist())
            .andExpect(jsonPath("$.decidedBy").doesNotExist())
            .andExpect(jsonPath("$.actions").value(org.hamcrest.Matchers.contains("MESSAGE", "WITHDRAW")));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = { "SELLER|OPEN|MESSAGE,REFUND,CONTEST", "SELLER|UNDER_REVIEW|MESSAGE,REFUND", "ADMIN|OPEN|MESSAGE",
            "ADMIN|UNDER_REVIEW|MESSAGE,DECIDE", "BUYER|UNDER_REVIEW|MESSAGE,WITHDRAW", "BUYER|SPLIT|", "SELLER|WITHDRAWN|", "ADMIN|REFUNDED|" })
    void theServerSaysWhatEachViewerCanDo(Actor viewer, EDisputeState state, String actions) {
        org.assertj.core.api.Assertions.assertThat(String.join(",", view(viewer, state).actions())).isEqualTo(actions == null ? "" : actions);
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"reason\":\"NOT_AS_DESCRIBED\"}", "{\"text\":\"x\"}", "{\"reason\":\"BORED\",\"text\":\"x\"}",
            "{\"reason\":\"NOT_RECEIVED\",\"text\":\"  \"}" })
    void anIncompleteReportIs400(String body) throws Exception {
        mvc.perform(json(post(URL), TestTokens.buyer(), body)).andExpect(status().isBadRequest());
        mvc.perform(json(post(URL), TestTokens.buyer(), "{\"reason\":\"NOT_RECEIVED\",\"text\":\"" + "x".repeat(2001) + "\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(json(post(URL + "/messages"), TestTokens.buyer(), "{}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(URL + "/response"), TestTokens.seller(), "{\"text\":\"x\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(disputes);
    }

    @ParameterizedTest
    @ValueSource(strings = { "[{\"alt\":\"x\"}]", "[{\"mediaId\":\"m-1\"}]", "[{\"mediaId\":\"m-1\",\"alt\":\" \"}]", "[null]",
            "[{\"mediaId\":\"1\",\"alt\":\"x\"},{\"mediaId\":\"2\",\"alt\":\"x\"},{\"mediaId\":\"3\",\"alt\":\"x\"},{\"mediaId\":\"4\",\"alt\":\"x\"},{\"mediaId\":\"5\",\"alt\":\"x\"},{\"mediaId\":\"6\",\"alt\":\"x\"}]" })
    void photosNeedAnIdAndADescriptionAndAreAtMostFive(String photos) throws Exception {
        mvc.perform(json(post(URL), TestTokens.buyer(), "{\"reason\":\"NOT_RECEIVED\",\"text\":\"x\",\"photos\":" + photos + "}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(URL + "/messages"), TestTokens.buyer(), "{\"text\":\"x\",\"photos\":" + photos + "}")).andExpect(status().isBadRequest());
        mvc.perform(json(post(URL + "/response"), TestTokens.seller(), "{\"action\":\"CONTEST\",\"text\":\"x\",\"photos\":" + photos + "}")).andExpect(status().isBadRequest());
        verifyNoInteractions(disputes);
    }

    @Test
    void refusalsKeepTheirReason() throws Exception {
        when(disputes.open(any(), any(), any(), any())).thenThrow(ApiException.conflict("This parcel can be reported missing from 2026-12-18"));
        mvc.perform(json(post(URL), TestTokens.buyer(), "{\"reason\":\"NOT_RECEIVED\",\"text\":\"x\"}")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value("This parcel can be reported missing from 2026-12-18"));
        when(disputes.get("o-1")).thenThrow(ApiException.notFound("This order has no dispute"));
        mvc.perform(get(URL).header(AUTH, bearer(TestTokens.buyer()))).andExpect(status().isNotFound());
    }

    @Test
    void theSellerAnswers() throws Exception {
        when(disputes.respond(any(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any())).thenReturn(view(Actor.SELLER, EDisputeState.UNDER_REVIEW));
        mvc.perform(json(post(URL + "/response"), TestTokens.seller(), "{\"action\":\"CONTEST\",\"text\":\"As shown\"}")).andExpect(status().isOk());
        verify(disputes).respond("o-1", false, "As shown", null);
        mvc.perform(json(post(URL + "/response"), TestTokens.seller(), "{\"action\":\"REFUND\"}")).andExpect(status().isOk());
        verify(disputes).respond("o-1", true, null, null);
    }

    @Test
    void adminsDecideInDecimalsStoredAsCents() throws Exception {
        when(disputes.decide(any(), any(), any(), any())).thenReturn(view(Actor.ADMIN, EDisputeState.SPLIT));
        String url = "/api/admin/disputes/o-1/decision";
        mvc.perform(json(post(url), TestTokens.admin(), "{\"outcome\":\"SPLIT\",\"refundAmount\":12.50,\"explanation\":\"Half\"}")).andExpect(status().isOk());
        verify(disputes).decide("o-1", EDisputeState.SPLIT, 1250L, "Half");
        mvc.perform(json(post(url), TestTokens.admin(), "{\"outcome\":\"REFUNDED\",\"refundAmount\":1,\"explanation\":\"All\"}")).andExpect(status().isOk());
        verify(disputes).decide("o-1", EDisputeState.REFUNDED, null, "All");
        for (String bad : List.of("{\"outcome\":\"SPLIT\",\"explanation\":\"x\"}", "{\"outcome\":\"SPLIT\",\"refundAmount\":1.005,\"explanation\":\"x\"}",
                "{\"outcome\":\"WITHDRAWN\",\"explanation\":\"x\"}", "{\"outcome\":\"OPEN\",\"explanation\":\"x\"}", "{\"outcome\":\"REFUNDED\"}")) {
            mvc.perform(json(post(url), TestTokens.admin(), bad)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void theQueueAndDecisionsAreForAdmins() throws Exception {
        when(disputes.page(any(), anyInt(), anyInt())).thenReturn(new DisputePage(List.of(view(Actor.ADMIN, EDisputeState.UNDER_REVIEW)), 1, 1));
        mvc.perform(get("/api/admin/disputes").header(AUTH, bearer(TestTokens.admin()))).andExpect(status().isOk())
            .andExpect(jsonPath("$.waiting").value(1)).andExpect(jsonPath("$.disputes[0].orderId").value("o-1"));
        for (String token : List.of(TestTokens.buyer(), TestTokens.seller())) {
            mvc.perform(get("/api/admin/disputes").header(AUTH, bearer(token))).andExpect(status().isForbidden());
            mvc.perform(json(post("/api/admin/disputes/o-1/decision"), token, "{\"outcome\":\"REFUNDED\",\"explanation\":\"x\"}"))
                .andExpect(status().isForbidden());
        }
    }

    @Test
    void nobodyWithoutAToken() throws Exception {
        for (MockHttpServletRequestBuilder r : List.of(get(URL), post(URL), post(URL + "/messages"), post(URL + "/response"),
                post(URL + "/withdraw"), get("/api/admin/disputes"), post("/api/admin/disputes/o-1/decision"))) {
            mvc.perform(r.contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(disputes);
    }

    /** The page words things differently for each of them, also once the dispute has ended and nothing can be done. */
    @Test
    void theAnswerSaysWhoIsLooking() throws Exception {
        when(disputes.get("o-1")).thenReturn(view(Actor.SELLER, EDisputeState.WITHDRAWN));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(URL)
                .header("Authorization", TestTokens.bearer(TestTokens.seller())))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.viewer").value("SELLER"));
    }
}
