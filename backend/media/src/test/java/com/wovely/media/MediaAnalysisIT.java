package com.wovely.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wovely.common.events.MediaAnalyzed;
import com.wovely.media.models.Media;
import com.wovely.media.services.MediaAnalyzer;
import com.wovely.media.services.PerceptualHash;
import com.wovely.media.support.AbstractMediaIT;
import com.wovely.media.support.TestImages;
import com.wovely.media.support.TestTokens;

/**
 * PLAN.md 7.3 against real Mongo, Garage and RabbitMQ with a stub vision service: listing and lookup photos get a
 * pHash and an embedding in the background, vision outages degrade to pHash and recover, only the owner may search
 * with a photo, and search hears about analysed listing photos.
 */
class MediaAnalysisIT extends AbstractMediaIT {

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired MediaAnalyzer analyzer;
    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin amqp;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void visionBack() {
        VISION_UP.set(true);
    }

    /** Upload as the browser does, then confirm; returns the media id. */
    private String upload(String token, String purpose, byte[] photo) throws Exception {
        String body = mvc.perform(post("/api/media/uploads").header("Authorization", TestTokens.bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"" + purpose + "\",\"contentType\":\"image/jpeg\",\"sizeBytes\":" + photo.length + "}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode ticket = json.readTree(body);
        HttpResponse<String> put = http.send(HttpRequest.newBuilder(URI.create(ticket.get("uploadUrl").asText()))
                .header("Content-Type", "image/jpeg").PUT(HttpRequest.BodyPublishers.ofByteArray(photo)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).isEqualTo(200);
        String id = ticket.get("id").asText();
        mvc.perform(post("/api/media/" + id + "/confirm").header("Authorization", TestTokens.bearer(token)))
            .andExpect(status().isOk());
        return id;
    }

    private Media await(String id, Predicate<Media> until) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        Media m = mongo.findById(id, Media.class);
        while (!until.test(m) && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
            m = mongo.findById(id, Media.class);
        }
        assertThat(until.test(m)).as("media %s: %s", id, m).isTrue();
        return m;
    }

    @Test
    void aListingPhotoGetsItsFeaturesInTheBackgroundWithTheServiceKey() throws Exception {
        byte[] photo = TestImages.fixture("seed-basket.jpg");
        String id = upload(TestTokens.seller(), "LISTING", photo);

        Media done = await(id, m -> m.getEmbedding() != null);
        assertThat(done.getEmbedding()).containsExactly(0.6f, 0.8f);
        assertThat(done.getEmbeddingModel()).isEqualTo("stub/clip");
        assertThat(done.getAnalysisPending()).isNull();
        // the pHash is of the stored, re-encoded copy: still the same picture
        assertThat(PerceptualHash.distance(done.getPhash(), PerceptualHash.of(photo))).isLessThanOrEqualTo(4);
        assertThat(VISION_KEYS).contains("test-internal-key");

        mvc.perform(post("/internal/media/features").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[\"" + id + "\",\"missing\"]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].embeddingModel").value("stub/clip"))
            .andExpect(jsonPath("$[0].phash").value(done.getPhash()));
    }

    @Test
    void reviewPhotosAreNeverAnalysed() throws Exception {
        String id = upload(TestTokens.buyer(), "REVIEW", TestImages.fixture("seed-mug.jpg"));
        Thread.sleep(800);
        Media m = mongo.findById(id, Media.class);
        assertThat(m.getPhash()).isNull();
        assertThat(m.getAnalysisPending()).isNull();
    }

    @Test
    void visionDownMeansPhashNowAndTheEmbeddingLater() throws Exception {
        VISION_UP.set(false);
        String id = upload(TestTokens.seller(), "LISTING", TestImages.fixture("seed-vase.jpg"));

        Media partial = await(id, m -> m.getPhash() != null);
        assertThat(partial.getEmbedding()).isNull();
        assertThat(partial.getAnalysisPending()).isTrue();
        assertThat(partial.getNextAnalysisAt()).isAfter(Instant.now());

        VISION_UP.set(true);
        mongo.updateFirst(Query.query(Criteria.where("_id").is(id)), new Update().set("nextAnalysisAt", Instant.now()),
                Media.class); // skip the back-off
        Media done = await(id, m -> m.getEmbedding() != null);
        assertThat(done.getPhash()).isEqualTo(partial.getPhash());
        assertThat(done.getAnalysisPending()).isNull();
    }

    @Test
    void onlyTheOwnerCanSearchWithALookupPhotoAndItIsAnalysedOnTheSpot() throws Exception {
        String id = upload(TestTokens.seller(), "LOOKUP", TestImages.fixture("seed-basket.jpg"));

        mvc.perform(post("/internal/media/" + id + "/analyze").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content("{\"ownerId\":\"" + TestTokens.OTHER_SELLER_ID + "\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/media/" + id + "/analyze").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content("{\"ownerId\":\"" + TestTokens.SELLER_ID + "\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.purpose").value("LOOKUP"))
            .andExpect(jsonPath("$.embedding.length()").value(2))
            .andExpect(jsonPath("$.phash").isNumber());
        // a lookup photo is private, even to someone who guesses its id
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/media/" + id)
                .header("Authorization", TestTokens.bearer(TestTokens.otherSeller())))
            .andExpect(status().isNotFound());
    }

    @Test
    void buyersCannotUploadLookupPhotos() throws Exception {
        mvc.perform(post("/api/media/uploads").header("Authorization", TestTokens.bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"LOOKUP\",\"contentType\":\"image/jpeg\",\"sizeBytes\":1000}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void anAnalysedListingPhotoIsAnnouncedToSearch() throws Exception {
        Queue queue = new Queue("it.media-analyzed." + java.util.UUID.randomUUID(), true, false, false);
        amqp.declareQueue(queue);
        amqp.declareBinding(BindingBuilder.bind(queue).to(new TopicExchange(MediaAnalyzed.EXCHANGE)).with(MediaAnalyzed.ROUTING_KEY));
        try {
            String id = upload(TestTokens.seller(), "LISTING", TestImages.fixture("seed-mug.jpg"));
            await(id, m -> m.getEmbedding() != null);
            mvc.perform(post("/internal/media/attach").header("X-Internal-Api-Key", "test-internal-key")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"ownerId\":\"" + TestTokens.SELLER_ID
                            + "\",\"purpose\":\"LISTING\",\"ids\":[\"" + id + "\"],\"attachedTo\":\"listing:p-77\"}"))
                .andExpect(status().isOk());
            // analysed again after attaching (e.g. the backfill or a retry): now it is announced with its target
            mongo.updateFirst(Query.query(Criteria.where("_id").is(id)),
                    new Update().unset("embedding").set("analysisPending", true).set("nextAnalysisAt", Instant.now()), Media.class);

            MediaAnalyzed event = null;
            long deadline = System.currentTimeMillis() + 15_000;
            while (event == null && System.currentTimeMillis() < deadline) {
                Object o = rabbit.receiveAndConvert(queue.getName(), 500);
                if (o instanceof MediaAnalyzed e && e.mediaId().equals(id)) event = e;
            }
            assertThat(event).isNotNull();
            assertThat(event.attachedTo()).isEqualTo("listing:p-77");
            assertThat(event.hasEmbedding()).isTrue();
            assertThat(await(id, m -> m.getAnalyzedOutboxPending() == null).getAnalyzedOutboxPending()).isNull();
        } finally {
            amqp.deleteQueue(queue.getName());
        }
    }

    @Test
    void theBackfillQueuesOldListingPhotosOnce() throws Exception {
        String id = upload(TestTokens.seller(), "LISTING", TestImages.fixture("seed-basket.jpg"));
        await(id, m -> m.getEmbedding() != null);
        mongo.updateFirst(Query.query(Criteria.where("_id").is(id)),
                new Update().unset("phash").unset("embedding").unset("analysisAttempts").unset("analysisPending"), Media.class);
        assertThat(analyzer.backfill()).isGreaterThanOrEqualTo(1);
        assertThat(analyzer.backfill()).as("idempotent").isZero();
        assertThat(await(id, m -> m.getEmbedding() != null).getPhash()).isNotNull();
        assertThat(List.of(id)).isNotEmpty();
    }
}
