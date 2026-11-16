package com.wovely.common.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import com.wovely.common.error.ApiException;

/** PLAN.md 7.2 — media's answers keep their meaning in the calling service. */
class MediaClientTest {

    private static final String BASE = "http://media:8084/internal/media";
    private MockRestServiceServer server;
    private MediaClient client;

    @BeforeEach
    void setUp() {
        RestTemplate rest = new RestTemplate();
        server = MockRestServiceServer.bindTo(rest).build();
        client = new MediaClient(rest, BASE + "/");
    }

    @Test
    void attachSendsOwnerPurposeIdsAndTargetAndReturnsReferences() {
        server.expect(requestTo(BASE + "/attach")).andExpect(method(HttpMethod.POST))
            .andExpect(content().json("{\"ownerId\":\"s-1\",\"purpose\":\"LISTING\",\"ids\":[\"m-1\"],\"attachedTo\":\"listing:p-1\"}"))
            .andRespond(withSuccess("[{\"id\":\"m-1\",\"purpose\":\"LISTING\",\"contentType\":\"image/jpeg\",\"width\":480,"
                + "\"height\":640,\"urls\":{\"card\":\"/img/s/c\"}}]", MediaType.APPLICATION_JSON));

        var refs = client.attach("s-1", "LISTING", List.of("m-1"), "listing:p-1");

        assertThat(refs).singleElement().satisfies(r -> {
            assertThat(r.width()).isEqualTo(480);
            assertThat(r.urls()).containsEntry("card", "/img/s/c");
        });
        server.verify();
    }

    @Test
    void nothingToAttachMeansNoCall() {
        assertThat(client.attach("s-1", "LISTING", List.of(), "listing:p-1")).isEmpty();
        server.verify();
    }

    @Test
    void someoneElsesPhotoStaysA403WithMediasMessage() {
        server.expect(requestTo(BASE + "/attach")).andRespond(withStatus(HttpStatus.FORBIDDEN)
            .contentType(MediaType.APPLICATION_JSON).body("{\"status\":403,\"message\":\"Photo m-9 belongs to someone else\"}"));

        assertThatThrownBy(() -> client.attach("s-1", "LISTING", List.of("m-9"), "listing:p-1"))
            .isInstanceOfSatisfying(ApiException.class, e -> {
                assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(e.getMessage()).isEqualTo("Photo m-9 belongs to someone else");
            });
    }

    @Test
    void anUnreachableMediaServiceIs503() {
        MediaClient offline = new MediaClient(new RestTemplate(), "http://127.0.0.1:1/internal/media");
        assertThatThrownBy(() -> offline.attach("s-1", "LISTING", List.of("m-1"), "listing:p-1"))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void releasingKeepsThePhotosAndDetachingDeletesThem() {
        server.expect(requestTo(BASE + "/detach")).andExpect(content().json("{\"delete\":false}"))
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server.expect(requestTo(BASE + "/detach")).andExpect(content().json("{\"ids\":[\"m-2\"],\"attachedTo\":\"listing:p-1\",\"delete\":true}"))
            .andRespond(withStatus(HttpStatus.NO_CONTENT));

        client.release(List.of("m-1"), "listing:p-1");
        client.detachAndDelete(List.of("m-2"), "listing:p-1");
        server.verify();
    }

    @Test
    void anEmptyImportAnswerIsAnError() {
        server.expect(requestTo(BASE + "/import")).andRespond(withSuccess());
        assertThatThrownBy(() -> client.importFrom("s-1", "LISTING", "https://images.unsplash.com/x", "listing:p-1"))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void aFailedDetachIsOnlyLogged() {
        server.expect(requestTo(BASE + "/detach")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        client.detachAndDelete(List.of("m-2"), "listing:p-1"); // no exception
        server.verify();
    }
}
