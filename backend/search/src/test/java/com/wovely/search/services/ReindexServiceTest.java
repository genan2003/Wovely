package com.wovely.search.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.ProductChanged;
import com.wovely.search.config.SearchProperties;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.ListingWriter;

/** PLAN.md 8.2: a reindex loads every snapshot page into a fresh index and only then makes it live. */
class ReindexServiceTest {

    private final IndexManager indices = mock(IndexManager.class);
    private final ListingWriter writer = mock(ListingWriter.class);
    private final CatalogSnapshotClient snapshot = mock(CatalogSnapshotClient.class);
    private final SearchProperties props = new SearchProperties("http://os", "wovely-listings", "http://p", 2,
            Duration.ofMillis(1), Duration.ofSeconds(1));
    private final com.wovely.search.photos.PhotoIndex photos = mock(com.wovely.search.photos.PhotoIndex.class);
    private final ReindexService service = new ReindexService(indices, writer, snapshot, props, photos);

    private static ListingWriter.SnapshotItem item(String id) {
        return new ListingWriter.SnapshotItem(new ProductChanged(id, "s", 1, "APPROVED", id, null, null, null,
                List.of(), null, null, null, null, null, false, false, 100, null, 0, 0, null, Instant.now()), 1, 1);
    }

    private static ReindexService.Status running(String index) {
        return new ReindexService.Status(ReindexService.State.RUNNING, "admin", index, 0, Instant.now(), null, null);
    }

    @Test
    void loadsEveryPageThenPromotes() {
        when(indices.createIndex()).thenReturn("wovely-listings-2");
        when(snapshot.page(isNull())).thenReturn(new CatalogSnapshotClient.Page(List.of(item("a"), item("b")), "b"));
        when(snapshot.page("b")).thenReturn(new CatalogSnapshotClient.Page(List.of(item("c")), null));

        service.run(running(null), false);

        InOrder order = inOrder(indices, writer);
        order.verify(indices).createIndex();
        order.verify(indices).setBuilding("wovely-listings-2");
        order.verify(writer, times(2)).load(eq("wovely-listings-2"), anyList());
        order.verify(indices).promote("wovely-listings-2");
        verify(photos, times(2)).apply(anyList()); // photos repaired in place, page by page (PLAN.md 7.3)
        assertThat(service.status().state()).isEqualTo(ReindexService.State.DONE);
        assertThat(service.status().listings()).isEqualTo(3);
        assertThat(service.status().finishedAt()).isNotNull();
    }

    @Test
    void aFailedReindexDropsItsIndexAndKeepsTheLiveOne() {
        when(indices.createIndex()).thenReturn("wovely-listings-3");
        when(snapshot.page(any())).thenThrow(new RuntimeException("products down"));

        service.run(running(null), false);

        verify(indices).abandon("wovely-listings-3");
        verify(indices, never()).promote(anyString());
        assertThat(service.status().state()).isEqualTo(ReindexService.State.FAILED);
        assertThat(service.status().error()).contains("products down");
    }

    @Test
    void firstLoadRetriesUntilProductsAnswers() {
        when(snapshot.page(isNull()))
            .thenThrow(new RuntimeException("connection refused"))
            .thenReturn(new CatalogSnapshotClient.Page(List.of(item("a")), null));

        service.run(running("wovely-listings-1"), true);

        verify(indices, never()).createIndex();
        verify(indices).promote("wovely-listings-1");
        assertThat(service.status().state()).isEqualTo(ReindexService.State.DONE);
    }

    @Test
    void onlyOneReindexAtATime() {
        service.start("admin"); // the worker may or may not have finished; force RUNNING for the check
        ReindexService fresh = new ReindexService(indices, writer, snapshot, props, photos);
        when(snapshot.page(any())).thenAnswer(inv -> {
            Thread.sleep(500);
            return new CatalogSnapshotClient.Page(List.of(), null);
        });
        when(indices.createIndex()).thenReturn("x");
        fresh.start("admin");
        assertThatThrownBy(() -> fresh.start("admin")).isInstanceOf(ApiException.class)
            .hasFieldOrPropertyWithValue("status", org.springframework.http.HttpStatus.CONFLICT);
    }

    @Test
    void bootstrapLoadsOnlyWhenThereIsNoLiveIndex() {
        when(indices.ensureWritable()).thenReturn(false);
        service.bootstrap();
        assertThat(service.status().state()).isEqualTo(ReindexService.State.IDLE);
    }

    @Test
    void bootstrapToleratesOpenSearchBeingDown() {
        doThrow(new RuntimeException("down")).when(indices).ensureWritable();
        service.bootstrap();
        assertThat(service.status().state()).isEqualTo(ReindexService.State.IDLE);
    }
}
