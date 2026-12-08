package com.wovely.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.events.ProductChanged;
import com.wovely.common.events.StockChanged;

/** PLAN.md 8.2: events become version-guarded scripted upserts, sent to every index that must see them. */
class ListingWriterTest {

    private final OpenSearchHttp os = mock(OpenSearchHttp.class);
    private final IndexManager indices = mock(IndexManager.class);
    private final ListingWriter writer = new ListingWriter(os, indices);

    static ProductChanged event(String id, long version, String status) {
        return new ProductChanged(id, "seller-1", version, status, "Pulover", "Lana", "Clothing", "Clothing > Women",
                List.of("wool"), "Sibiu", "Sibiu", 45.79, 24.15, "ZERO", true, true, 15_000L,
                new ProductChanged.Cover("m-1", "A jumper", 800, 1000, Map.of("card", "/img/c")), 4.5, 2,
                Instant.parse("2026-11-01T10:00:00Z"), Instant.now());
    }

    private static List<JsonNode> lines(String ndjson) throws Exception {
        List<JsonNode> out = new java.util.ArrayList<>();
        for (String line : ndjson.split("\n")) {
            out.add(OpenSearchHttp.JSON.readTree(line));
        }
        return out;
    }

    @Test
    void productEventGoesToTheLiveAndTheBuildingIndex() throws Exception {
        when(indices.writeTargets()).thenReturn(List.of("live", "building"));
        when(os.bulk(anyString())).thenReturn(OpenSearchHttp.JSON.createObjectNode());

        writer.apply(event("p-1", 7, "APPROVED"));

        ArgumentCaptor<String> nd = ArgumentCaptor.forClass(String.class);
        verify(os).bulk(nd.capture());
        List<JsonNode> l = lines(nd.getValue());
        assertThat(l).hasSize(4);
        assertThat(l.get(0).at("/update/_index").asText()).isEqualTo("live");
        assertThat(l.get(2).at("/update/_index").asText()).isEqualTo("building");
        assertThat(l.get(0).at("/update/_id").asText()).isEqualTo("p-1");
        assertThat(l.get(1).path("scripted_upsert").asBoolean()).isTrue();
        assertThat(l.get(1).at("/script/source").asText()).contains("ctx._source.version > params.version");
        assertThat(l.get(1).at("/script/params/version").asLong()).isEqualTo(7);
        assertThat(l.get(1).at("/script/params/doc/forSale").asBoolean()).isTrue();
    }

    @Test
    void stockEventOnlyMovesForwardAndNeverGoesNegative() throws Exception {
        when(indices.writeTargets()).thenReturn(List.of("live"));
        when(os.bulk(anyString())).thenReturn(OpenSearchHttp.JSON.createObjectNode());

        writer.apply(new StockChanged("p-1", "seller-1", -3, 5, true, 9L, Instant.now()));

        ArgumentCaptor<String> nd = ArgumentCaptor.forClass(String.class);
        verify(os).bulk(nd.capture());
        JsonNode script = lines(nd.getValue()).get(1).path("script");
        assertThat(script.path("source").asText()).contains("ctx._source.stockVersion >= params.version");
        assertThat(script.at("/params/quantity").asInt()).isZero();
        assertThat(script.at("/params/version").asLong()).isEqualTo(9);
    }

    @Test
    void snapshotWritesListingAndStockIntoOneIndex() throws Exception {
        when(os.bulk(anyString())).thenReturn(OpenSearchHttp.JSON.createObjectNode());
        writer.load("new-index", List.of(new ListingWriter.SnapshotItem(event("p-1", 3, "APPROVED"), 5, 11)));
        ArgumentCaptor<String> nd = ArgumentCaptor.forClass(String.class);
        verify(os).bulk(nd.capture());
        List<JsonNode> l = lines(nd.getValue());
        assertThat(l).hasSize(4);
        assertThat(l.get(2).at("/update/_index").asText()).isEqualTo("new-index");
        assertThat(l.get(3).at("/script/params/quantity").asInt()).isEqualTo(5);
        verify(indices, never()).writeTargets();
    }

    @Test
    void hiddenListingKeepsItsDocumentButIsNotForSale() {
        Map<String, Object> doc = ListingWriter.document(event("p-1", 3, "ARCHIVED"));
        assertThat(doc).containsEntry("forSale", false).containsEntry("version", 3L).containsEntry("status", "ARCHIVED");
    }

    @Test
    void badCoordinatesAreDroppedAndNullsAreKept() {
        ProductChanged e = new ProductChanged("p-1", "s", 1, "APPROVED", "n", null, null, null, null, null, null,
                95.0, 10.0, null, false, false, 100, null, 0, 0, null, Instant.now());
        Map<String, Object> doc = ListingWriter.document(e);
        assertThat(doc).containsEntry("location", null).containsEntry("cover", null).containsKey("description");
        assertThat(doc.get("materials")).isEqualTo(List.of());
        assertThat(ListingWriter.validCoordinates(45, 24)).isTrue();
        assertThat(ListingWriter.validCoordinates(45, 181)).isFalse();
    }

    @Test
    void noIndexYetIsAnError() {
        when(indices.writeTargets()).thenReturn(List.of());
        assertThatThrownBy(() -> writer.apply(event("p-1", 1, "APPROVED"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aFailedItemInTheBulkIsRaised() {
        when(indices.writeTargets()).thenReturn(List.of("live"));
        JsonNode res = OpenSearchHttp.JSON.valueToTree(Map.of("errors", true, "items", List.of(Map.of("update",
                Map.of("status", 400, "error", Map.of("type", "mapper_parsing_exception", "reason", "bad"))))));
        when(os.bulk(anyString())).thenReturn(res);
        assertThatThrownBy(() -> writer.apply(event("p-1", 1, "APPROVED")))
            .isInstanceOf(OpenSearchHttp.OpenSearchException.class)
            .hasMessageContaining("mapper_parsing_exception");
    }
}
