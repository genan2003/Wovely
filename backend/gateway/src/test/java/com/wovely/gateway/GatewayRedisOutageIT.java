package com.wovely.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

/** Rate limiting fails open when Redis stops answering, and quickly: it used to hold every API call for 60 s. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient(timeout = "PT70S")
class GatewayRedisOutageIT {

    static final MockWebServer CORE = new MockWebServer();
    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4.1-alpine").withExposedPorts(6379);

    @Autowired WebTestClient client;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws IOException {
        REDIS.start();
        CORE.start();
        r.add("JWT_SECRET", () -> GatewayRoutingIT.SECRET);
        r.add("REDIS_HOST", REDIS::getHost);
        r.add("REDIS_PORT", () -> REDIS.getMappedPort(6379));
        r.add("CORE_URL", () -> "http://localhost:" + CORE.getPort());
    }

    @AfterAll
    static void stop() throws IOException {
        CORE.shutdown();
        REDIS.stop();
    }

    private Duration timedGet() {
        CORE.enqueue(new MockResponse().setBody("{}"));
        Instant start = Instant.now();
        client.get().uri("/api/user/me").exchange().expectStatus().isOk();
        return Duration.between(start, Instant.now());
    }

    @Test
    void requestsStillGoThroughWithinSeconds() {
        timedGet(); // connects to Redis
        DockerClientFactory.instance().client().pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            assertThat(timedGet()).isLessThan(Duration.ofSeconds(5));
        } finally {
            DockerClientFactory.instance().client().unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
    }
}
