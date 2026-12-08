package com.wovely.notifications.support;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import com.sun.net.httpserver.HttpServer;

/**
 * Integration base (PLAN.md 8.3): real MongoDB, RabbitMQ and Mailpit (same images as docker-compose), and a stub of
 * core's {@code /internal/users/{id}/contact} that answers from {@link #CONTACTS} and checks the service key.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractNotificationsIT {

    @ServiceConnection
    protected static final MongoDBContainer MONGO = new MongoDBContainer("mongo:9.0.4");

    @ServiceConnection
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

    protected static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.34.1")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/livez").forPort(8025));

    /** userId → email; a missing user answers 404. */
    protected static final Map<String, String> CONTACTS = new ConcurrentHashMap<>();
    protected static final HttpServer CORE;

    static {
        MONGO.start();
        RABBIT.start();
        MAILPIT.start();
        try {
            CORE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        CORE.createContext("/internal/users/", exchange -> {
            String[] parts = exchange.getRequestURI().getPath().split("/"); // "", internal, users, {id}, contact
            String id = parts.length > 3 ? parts[3] : "";
            boolean keyOk = "test-internal-key".equals(exchange.getRequestHeaders().getFirst("X-Internal-Api-Key"));
            String email = CONTACTS.get(id);
            int status = !keyOk ? 401 : email == null ? 404 : 200;
            byte[] body = (status == 200 ? "{\"id\":\"" + id + "\",\"username\":\"" + id + "\",\"email\":\"" + email
                    + "\",\"fullName\":null}" : "{}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        CORE.start();
    }

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry r) {
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        r.add("notifications.core-url", () -> "http://127.0.0.1:" + CORE.getAddress().getPort());
    }

    protected static final HttpClient HTTP = HttpClient.newHttpClient();

    /** Mailpit's message list as JSON text (GET /api/v1/search?query=to:...). */
    protected static String mailTo(String address) {
        try {
            String url = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + "/api/v1/search?query="
                    + java.net.URLEncoder.encode("to:" + address, StandardCharsets.UTF_8);
            return HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString())
                    .body();
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** How many emails Mailpit holds for {@code address}. */
    protected static int mailCount(String address) {
        var m = java.util.regex.Pattern.compile("\"messages_count\":(\\d+)").matcher(mailTo(address));
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }
}
