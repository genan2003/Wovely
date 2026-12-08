package com.wovely.media.events;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.common.events.MediaAnalyzed;
import com.wovely.common.events.MediaReady;
import com.wovely.media.models.EMediaStatus;
import com.wovely.media.models.Media;

/**
 * Outbox relay (same pattern as inventory, ADR 0001): media marked {@code outboxPending} in the same update that
 * made it READY is published with publisher confirms, then unmarked. A broker outage only delays events; nothing
 * is lost. At-least-once, message id {@code <mediaId>:ready}.
 */
@Component
public class MediaEventRelay {

    private static final Logger log = LoggerFactory.getLogger(MediaEventRelay.class);
    static final int BATCH = 200;

    private final MongoTemplate mongo;
    private final RabbitTemplate rabbit;

    public MediaEventRelay(MongoTemplate mongo, RabbitTemplate rabbit) {
        this.mongo = mongo;
        this.rabbit = rabbit;
    }

    @Scheduled(fixedDelayString = "${media.outbox.poll-ms:500}")
    public void publishPending() {
        List<Media> pending = mongo.find(Query.query(where("outboxPending").is(true).and("status").is(EMediaStatus.READY))
                .with(Sort.by("readyAt")).limit(BATCH), Media.class);
        for (Media media : pending) {
            try {
                publish(media);
            } catch (RuntimeException e) {
                log.warn("MediaReady for {} not published yet: {}", media.getId(), e.getMessage());
                return;
            }
        }
    }

    /** {@code MediaAnalyzed} for attached photos whose features were just stored (PLAN.md 7.3). */
    @Scheduled(fixedDelayString = "${media.outbox.poll-ms:500}")
    public void publishAnalyzed() {
        List<Media> pending = mongo.find(Query.query(where("analyzedOutboxPending").is(true)).limit(BATCH), Media.class);
        for (Media media : pending) {
            try {
                publishAnalyzed(media);
            } catch (RuntimeException e) {
                log.warn("MediaAnalyzed for {} not published yet: {}", media.getId(), e.getMessage());
                return;
            }
        }
    }

    void publishAnalyzed(Media media) {
        boolean embedded = media.getEmbedding() != null && !media.getEmbedding().isEmpty();
        MediaAnalyzed event = new MediaAnalyzed(media.getId(), media.getOwnerId(), media.getAttachedTo(), embedded,
                Instant.now());
        rabbit.invoke(ops -> {
            ops.convertAndSend(MediaAnalyzed.EXCHANGE, MediaAnalyzed.ROUTING_KEY, event, m -> {
                m.getMessageProperties().setMessageId(media.getId() + ":analyzed:" + embedded);
                return m;
            });
            ops.waitForConfirmsOrDie(5_000);
            return null;
        });
        // the flag is cleared only if nothing newer was stored meanwhile (an embedding after a pHash-only round)
        mongo.updateFirst(Query.query(where("_id").is(media.getId()).and("analyzedOutboxPending").is(true)
                .and("embeddingModel").is(media.getEmbeddingModel())), new Update().unset("analyzedOutboxPending"),
                Media.class);
    }

    void publish(Media media) {
        MediaReady event = new MediaReady(media.getId(), media.getOwnerId(), media.getPurpose().name(),
                media.getContentType(), media.getWidth(), media.getHeight(), media.getSizeBytes(),
                media.getReadyAt() != null ? media.getReadyAt() : Instant.now());
        rabbit.invoke(ops -> {
            ops.convertAndSend(MediaReady.EXCHANGE, MediaReady.ROUTING_KEY, event, m -> {
                m.getMessageProperties().setMessageId(media.getId() + ":ready");
                return m;
            });
            ops.waitForConfirmsOrDie(5_000);
            return null;
        });
        mongo.updateFirst(Query.query(where("_id").is(media.getId())), new Update().set("outboxPending", false),
                Media.class);
    }
}
