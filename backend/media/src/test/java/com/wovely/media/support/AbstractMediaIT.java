package com.wovely.media.support;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * Real infrastructure for the media service (PLAN.md 8.1): MongoDB, RabbitMQ, Garage and imgproxy, same versions as
 * docker-compose. Garage and imgproxy share a network so imgproxy reads {@code s3://} sources from Garage exactly as
 * in compose. JVM-wide singletons; tests create their own data.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractMediaIT {

    public static final String ACCESS_KEY = "GK00000000000000000000000000000001";
    public static final String SECRET_KEY = "1111111111111111111111111111111111111111111111111111111111111111";
    public static final String BUCKET = "wovely-media";
    public static final String IMGPROXY_KEY = "736563726574";
    public static final String IMGPROXY_SALT = "68656c6c6f";

    static final Network NETWORK = Network.newNetwork();

    @ServiceConnection
    protected static final MongoDBContainer MONGO = new MongoDBContainer("mongo:9.0.4");

    @ServiceConnection
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> GARAGE = new GenericContainer<>("dxflrs/garage:v2.5.0")
            .withNetwork(NETWORK).withNetworkAliases("garage")
            .withCopyFileToContainer(MountableFile.forClasspathResource("garage/garage.toml"), "/etc/garage.toml")
            .withEnv("GARAGE_DEFAULT_ACCESS_KEY", ACCESS_KEY)
            .withEnv("GARAGE_DEFAULT_SECRET_KEY", SECRET_KEY)
            .withEnv("GARAGE_DEFAULT_BUCKET", BUCKET)
            .withCommand("/garage", "server", "--single-node", "--default-bucket")
            .withExposedPorts(3900, 3903)
            .waitingFor(Wait.forHttp("/health").forPort(3903).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(2)));

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> IMGPROXY = new GenericContainer<>("darthsim/imgproxy:v4.0.24")
            .withNetwork(NETWORK)
            .withEnv("IMGPROXY_KEY", IMGPROXY_KEY)
            .withEnv("IMGPROXY_SALT", IMGPROXY_SALT)
            .withEnv("IMGPROXY_PATH_PREFIX", "/img")
            .withEnv("IMGPROXY_USE_S3", "true")
            .withEnv("IMGPROXY_S3_ENDPOINT", "http://garage:3900")
            .withEnv("IMGPROXY_S3_REGION", "garage")
            .withEnv("IMGPROXY_ALLOWED_SOURCES", "s3://" + BUCKET + "/media/") // as in compose: never incoming/
            .withEnv("IMGPROXY_AUTO_WEBP", "true")
            .withEnv("IMGPROXY_AUTO_AVIF", "true")
            .withEnv("AWS_ACCESS_KEY_ID", ACCESS_KEY)
            .withEnv("AWS_SECRET_ACCESS_KEY", SECRET_KEY)
            .withExposedPorts(8080)
            // the path prefix applies to the health endpoint too
            .waitingFor(Wait.forHttp("/img/health").forPort(8080).forStatusCode(200));

    /**
     * Stub of the vision sidecar (PLAN.md 7.3): answers {@code POST /internal/embed} with a fixed unit vector while
     * {@link #VISION_UP} is true, 503 otherwise; records the internal keys it saw.
     */
    public static final java.util.concurrent.atomic.AtomicBoolean VISION_UP = new java.util.concurrent.atomic.AtomicBoolean(true);
    public static final java.util.List<String> VISION_KEYS = new java.util.concurrent.CopyOnWriteArrayList<>();
    static final com.sun.net.httpserver.HttpServer VISION;

    static {
        try {
            VISION = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        VISION.createContext("/internal/embed", exchange -> {
            VISION_KEYS.add(String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Api-Key")));
            exchange.getRequestBody().readAllBytes();
            byte[] body = VISION_UP.get()
                    ? "{\"model\":\"stub/clip\",\"dimensions\":2,\"embedding\":[0.6,0.8]}".getBytes()
                    : "{\"detail\":\"down\"}".getBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(VISION_UP.get() ? 200 : 503, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        VISION.start();
        MONGO.start();
        RABBIT.start();
        GARAGE.start();
        IMGPROXY.start();
        awaitDefaultBucket();
    }

    public static String garageUrl() {
        return "http://" + GARAGE.getHost() + ":" + GARAGE.getMappedPort(3900);
    }

    public static String imgproxyUrl() {
        return "http://" + IMGPROXY.getHost() + ":" + IMGPROXY.getMappedPort(8080);
    }

    @DynamicPropertySource
    static void mediaProperties(DynamicPropertyRegistry registry) {
        registry.add("media.s3.endpoint", AbstractMediaIT::garageUrl);
        // the test client plays the browser and talks to Garage directly (nginx does this in compose)
        registry.add("media.s3.public-endpoint", AbstractMediaIT::garageUrl);
        registry.add("media.s3.access-key", () -> ACCESS_KEY);
        registry.add("media.s3.secret-key", () -> SECRET_KEY);
        registry.add("media.imgproxy.key", () -> IMGPROXY_KEY);
        registry.add("media.imgproxy.salt", () -> IMGPROXY_SALT);
        registry.add("media.storage.configure", () -> "true");
        registry.add("media.analysis.vision-url", () -> "http://127.0.0.1:" + VISION.getAddress().getPort());
    }

    /** Garage reports healthy slightly before --default-bucket has created the bucket. */
    private static void awaitDefaultBucket() {
        try (S3Client s3 = S3Client.builder().endpointOverride(URI.create(garageUrl())).region(Region.of("garage"))
                .forcePathStyle(true).httpClientBuilder(UrlConnectionHttpClient.builder())
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)))
                .build()) {
            long deadline = System.currentTimeMillis() + 60_000;
            while (true) {
                try {
                    s3.headBucket(b -> b.bucket(BUCKET));
                    return;
                } catch (RuntimeException e) {
                    if (System.currentTimeMillis() > deadline) {
                        throw e;
                    }
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        }
    }
}
