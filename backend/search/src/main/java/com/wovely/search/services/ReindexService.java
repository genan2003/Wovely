package com.wovely.search.services;

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.search.config.SearchProperties;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.ListingWriter;

/**
 * Full reindex from products' snapshot (PLAN.md 8.2, ADR 0007), in the background, one at a time.
 *
 * <ol>
 *   <li>A new index is created and put behind the building alias, so live events reach it from now on.</li>
 *   <li>The snapshot is loaded page by page with the same version-guarded writes as the events, so it doesn't
 *       matter which of the two arrives first for a listing.</li>
 *   <li>The aliases move in one atomic call and the old index is deleted: searches see the old index until the new
 *       one is complete (zero downtime).</li>
 * </ol>
 * On the very first start (no live index) the same load runs automatically into the index {@link IndexManager}
 * created, retrying until products answers. Anything a dead-letter queue swallowed is repaired by a reindex.
 */
@Service
public class ReindexService {

    private static final Logger log = LoggerFactory.getLogger(ReindexService.class);

    public enum State { IDLE, RUNNING, DONE, FAILED }

    /** What the last (or current) reindex did. */
    public record Status(State state, String trigger, String index, long listings, Instant startedAt,
            Instant finishedAt, String error) {
        static final Status IDLE = new Status(State.IDLE, null, null, 0, null, null, null);
    }

    private final IndexManager indices;
    private final ListingWriter writer;
    private final CatalogSnapshotClient snapshot;
    private final SearchProperties props;
    private final com.wovely.search.photos.PhotoIndex photos;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "search-reindex");
        t.setDaemon(true);
        return t;
    });
    private final AtomicReference<Status> status = new AtomicReference<>(Status.IDLE);

    public ReindexService(IndexManager indices, ListingWriter writer, CatalogSnapshotClient snapshot,
            SearchProperties props, com.wovely.search.photos.PhotoIndex photos) {
        this.photos = photos;
        this.indices = indices;
        this.writer = writer;
        this.snapshot = snapshot;
        this.props = props;
    }

    public Status status() {
        return status.get();
    }

    /** Starts a reindex into a fresh index; 409 while one is running. */
    public Status start(String trigger) {
        Status running = begin(trigger, null);
        worker.submit(() -> run(running, false));
        return running;
    }

    /** First start: fill the index created behind the building alias, retrying until products answers. */
    @EventListener(ApplicationReadyEvent.class)
    public void bootstrap() {
        boolean needed;
        try {
            photos.ensure();
            needed = indices.ensureWritable();
        } catch (RuntimeException e) {
            log.warn("OpenSearch not ready at start-up ({}); an admin reindex will build the index", e.getMessage());
            return;
        }
        if (needed) {
            Status running = begin("bootstrap", indices.buildingIndex());
            worker.submit(() -> run(running, true));
        }
    }

    private synchronized Status begin(String trigger, String index) {
        if (status.get().state() == State.RUNNING) {
            throw ApiException.conflict("A reindex is already running");
        }
        Status running = new Status(State.RUNNING, trigger, index, 0, Instant.now(), null, null);
        status.set(running);
        return running;
    }

    void run(Status started, boolean retryUntilDone) {
        String index = started.index();
        while (true) {
            try {
                if (index == null) {
                    index = indices.createIndex();
                    indices.setBuilding(index);
                }
                status.set(new Status(State.RUNNING, started.trigger(), index, 0, started.startedAt(), null, null));
                long count = load(index, started);
                indices.promote(index);
                status.set(new Status(State.DONE, started.trigger(), index, count, started.startedAt(), Instant.now(),
                        null));
                log.info("Reindex ({}) done: {} listings in {}", started.trigger(), count, index);
                return;
            } catch (RuntimeException e) {
                if (retryUntilDone) {
                    log.warn("First index load failed ({}); retrying in {}", e.getMessage(), props.bootstrapRetry());
                    if (!sleep(props.bootstrapRetry().toMillis())) {
                        return;
                    }
                    continue;
                }
                log.error("Reindex ({}) failed: {}", started.trigger(), e.getMessage());
                if (index != null) {
                    indices.abandon(index);
                }
                status.set(new Status(State.FAILED, started.trigger(), index, status.get().listings(),
                        started.startedAt(), Instant.now(), e.getMessage()));
                return;
            }
        }
    }

    private long load(String index, Status started) {
        long count = 0;
        String after = null;
        do {
            CatalogSnapshotClient.Page page = snapshot.page(after);
            if (!page.items().isEmpty()) {
                writer.load(index, page.items());
                // photos are updated in place (same guarded writes), so a reindex also repairs them (PLAN.md 7.3)
                photos.apply(page.items().stream().map(ListingWriter.SnapshotItem::product).toList());
                count += page.items().size();
                status.set(new Status(State.RUNNING, started.trigger(), index, count, started.startedAt(), null, null));
            }
            after = page.next();
        } while (after != null);
        return count;
    }

    private static boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
