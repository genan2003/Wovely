package com.wovely.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.yaml.snakeyaml.Yaml;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Contract between event publishers and consumers (PLAN.md 8.2): every event record, as the services' Jackson 3
 * message converter writes it, has exactly the fields its schema in {@code docs/api/events.asyncapi.yaml} declares,
 * with every required one present. Renaming a component without updating the published contract fails here.
 */
class EventContractTest {

    private static final Path ASYNCAPI = Path.of("..", "..", "docs", "api", "events.asyncapi.yaml");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static List<Object[]> events() {
        Instant now = Instant.parse("2026-12-01T10:00:00Z");
        return List.of(
                new Object[] { "StockChanged", new StockChanged("p-1", "s-1", 3, 5, true, 7, now) },
                new Object[] { "MediaReady", sample(MediaReady.class) },
                new Object[] { "MediaAnalyzed", new MediaAnalyzed("m-1", "s-1", "listing:p-1", true, now) },
                new Object[] { "ProductChanged", new ProductChanged("p-1", "s-1", 9, "APPROVED", "Pulover", "Lana",
                        "Clothing", "Clothing > Women", List.of("wool"), "Sibiu", "Sibiu", 45.79, 24.15, "ZERO", true,
                        true, 15_000, new ProductChanged.Cover("m-1", "A jumper", 800, 1000, Map.of("card", "/img/c")),
                        4.5, 2, now, now) },
                new Object[] { "OrderStatusChanged", new OrderStatusChanged("e-1", "o-1", "WOV-1", "b-1", "s-1",
                        "PROCESSING", "SHIPPED", "SELLER", "s-1", "Packed", now) },
                new Object[] { "ReturnStatusChanged", new ReturnStatusChanged("e-2", "r-1", "o-1", "WOV-1", "b-1",
                        "s-1", "REQUESTED", "APPROVED", "s-1", now) },
                new Object[] { "ListingModerated", new ListingModerated("e-3", "p-1", "Pulover", "s-1", "REJECTED",
                        "Blurry photos", now) },
                new Object[] { "PenaltyApplied", new PenaltyApplied("e-4", "u-1", "STATUS", "SUSPENDED", 1, now, now) },
                new Object[] { "MessageSent", new MessageSent("e-5", "m-1", "b-1", "ana", "s-1", "p-1", "Hello", now) },
                new Object[] { "SettlementRequested", new SettlementRequested("e-6", "return:r-1", "o-1",
                        SettlementRequested.Action.REFUND_AMOUNT, 2000L, now) },
                new Object[] { "StockReleaseRequested", new StockReleaseRequested("e-7", "cancel:o-1", "s-1",
                        List.of(new StockReleaseRequested.Line("p-1", 2)), now) },
                new Object[] { "DisputeChanged", new DisputeChanged("e-8", "o-1", "ORD-1", "b-1", "s-1", DisputeChanged.Kind.DECIDED,
                        "SPLIT", "ADMIN", "a-1", now, 500L, now) });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> schema(String name) throws Exception {
        try (InputStream in = Files.newInputStream(ASYNCAPI)) {
            Map<String, Object> doc = new Yaml().load(in);
            Map<String, Object> components = (Map<String, Object>) doc.get("components");
            Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
            assertThat(schemas).as("schema %s in %s", name, ASYNCAPI).containsKey(name);
            return (Map<String, Object>) schemas.get(name);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("events")
    @SuppressWarnings("unchecked")
    void serialisedEventMatchesItsPublishedSchema(String name, Object event) throws Exception {
        Map<String, Object> schema = schema(name);
        Set<String> declared = new TreeSet<>(((Map<String, Object>) schema.get("properties")).keySet());

        JsonNode json = JSON.valueToTree(event);
        Set<String> written = new TreeSet<>(json.propertyNames());
        assertThat(written).as("fields of %s on the wire", name).isEqualTo(declared);

        for (String required : (List<String>) schema.get("required")) {
            assertThat(json.path(required).isNull() || json.path(required).isMissingNode())
                .as("%s.%s is required", name, required).isFalse();
        }
        assertThat(json.path("occurredAt").asString()).as("dates are ISO-8601 strings").isEqualTo("2026-12-01T10:00:00Z");
    }

    /** A MediaReady with every component filled, whatever its constructor looks like. */
    private static Object sample(Class<?> record) {
        try {
            var components = record.getRecordComponents();
            List<Object> args = new ArrayList<>();
            for (var c : components) {
                Class<?> t = c.getType();
                args.add(t == String.class ? "x" : t == int.class ? 1 : t == long.class ? 1L : t == boolean.class
                        ? true : t == Instant.class ? Instant.parse("2026-12-01T10:00:00Z")
                        : t.isEnum() ? t.getEnumConstants()[0] : null);
            }
            Class<?>[] types = Arrays.stream(components).map(c -> c.getType()).toArray(Class<?>[]::new);
            return record.getDeclaredConstructor(types).newInstance(args.toArray());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
