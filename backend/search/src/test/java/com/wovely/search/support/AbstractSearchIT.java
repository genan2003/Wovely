package com.wovely.search.support;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import com.sun.net.httpserver.HttpServer;
import com.wovely.search.index.ListingWriter;

/**
 * Real infrastructure for the search service (PLAN.md 8.2): OpenSearch and RabbitMQ in the same versions as
 * docker-compose, plus an in-process HTTP stub for products' {@code /internal/products/snapshot} that serves
 * {@link #SNAPSHOT} (and checks the internal key). JVM-wide singletons; tests use their own listing ids.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractSearchIT {

    public static final String OPENSEARCH_IMAGE = "opensearchproject/opensearch:3.10.1";

    @ServiceConnection
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> OPENSEARCH = new GenericContainer<>(OPENSEARCH_IMAGE)
            .withEnv("discovery.type", "single-node")
            .withEnv("DISABLE_SECURITY_PLUGIN", "true")
            .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
            .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withExposedPorts(9200)
            .waitingFor(Wait.forHttp("/_cluster/health").forPort(9200).forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(3)));

    /** What the snapshot stub serves, in id order, one page of everything. */
    protected static final List<ListingWriter.SnapshotItem> SNAPSHOT = new CopyOnWriteArrayList<>();
    /** Media's features per photo id, served by the stub's /internal/media endpoints (PLAN.md 7.3). */
    public static final java.util.Map<String, com.wovely.common.media.MediaFeatures> MEDIA =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Internal keys the stub saw, to prove the reindex authenticates. */
    protected static final List<String> SNAPSHOT_KEYS = new CopyOnWriteArrayList<>();
    private static final HttpServer PRODUCTS;
    /** Jackson 3, like products' controllers: writes Instants as ISO strings. */
    private static final tools.jackson.databind.json.JsonMapper STUB_JSON = tools.jackson.databind.json.JsonMapper.builder().build();

    static {
        RABBIT.start();
        OPENSEARCH.start();
        try {
            PRODUCTS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        PRODUCTS.createContext("/internal/products/snapshot", exchange -> {
            SNAPSHOT_KEYS.add(String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Api-Key")));
            String query = exchange.getRequestURI().getQuery();
            boolean firstPage = query == null || !query.contains("after=");
            List<ListingWriter.SnapshotItem> items = firstPage ? new ArrayList<>(SNAPSHOT) : List.of();
            java.util.Map<String, Object> page = new java.util.HashMap<>();
            page.put("items", items);
            page.put("next", null);
            String body = STUB_JSON.writeValueAsString(page);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        PRODUCTS.createContext("/internal/media/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            com.fasterxml.jackson.databind.JsonNode req = com.wovely.search.index.OpenSearchHttp.JSON.readTree(exchange.getRequestBody());
            int status = 200;
            Object answer;
            if (path.endsWith("/features")) {
                java.util.List<Object> found = new java.util.ArrayList<>();
                req.path("ids").forEach(id -> { if (MEDIA.containsKey(id.asText())) found.add(MEDIA.get(id.asText())); });
                answer = found;
            } else {
                String id = path.substring("/internal/media/".length(), path.length() - "/analyze".length());
                com.wovely.common.media.MediaFeatures f = MEDIA.get(id);
                if (f == null) { status = 404; answer = java.util.Map.of("message", "Photo not found"); }
                else if (!f.ownerId().equals(req.path("ownerId").asText())) { status = 403; answer = java.util.Map.of("message", "x"); }
                else answer = f;
            }
            byte[] bytes = STUB_JSON.writeValueAsString(answer).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        PRODUCTS.start();
    }

    public static String opensearchUrl() {
        return "http://" + OPENSEARCH.getHost() + ":" + OPENSEARCH.getMappedPort(9200);
    }

    @DynamicPropertySource
    static void searchProperties(DynamicPropertyRegistry registry) {
        registry.add("search.opensearch-url", AbstractSearchIT::opensearchUrl);
        registry.add("search.photos.media-url",
                () -> "http://127.0.0.1:" + PRODUCTS.getAddress().getPort() + "/internal/media");
        registry.add("search.photos.dimensions", () -> "8");
        registry.add("search.snapshot-url",
                () -> "http://127.0.0.1:" + PRODUCTS.getAddress().getPort() + "/internal/products/snapshot");
    }
}
