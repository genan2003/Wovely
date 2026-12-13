package com.wovely.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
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
import com.wovely.common.events.MediaReady;
import com.wovely.media.models.EMediaStatus;
import com.wovely.media.models.Media;
import com.wovely.media.services.MediaService;
import com.wovely.media.support.AbstractMediaIT;
import com.wovely.media.support.TestImages;
import com.wovely.media.support.TestTokens;

import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/** PLAN.md 8.1 — the whole upload path against Garage and imgproxy. */
class MediaFlowIT extends AbstractMediaIT {

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired S3Client s3;
    @Autowired MediaService service;
    @Autowired AmqpAdmin amqp;
    @Autowired com.wovely.media.services.ImgproxyUrls imgproxy;
    @Autowired RabbitTemplate rabbit;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    private JsonNode ticket(String token, String purpose, String type, long size) throws Exception {
        String body = mvc.perform(post("/api/media/uploads").header("Authorization", TestTokens.bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"" + purpose + "\",\"contentType\":\"" + type + "\",\"sizeBytes\":" + size + "}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    /** What the browser does with the ticket. */
    private HttpResponse<String> put(JsonNode ticket, String contentType, byte[] body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(ticket.get("uploadUrl").asText()))
                .header("Content-Type", contentType).PUT(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private boolean exists(String key) {
        try {
            s3.headObject(b -> b.bucket(BUCKET).key(key));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        }
    }

    private Media media(String id) {
        return mongo.findById(id, Media.class);
    }

    @Test
    void aPhoneJpegGoesFromBrowserToStoreToThumbnailWithoutItsGpsPosition() throws Exception {
        // exclusive (gone with the connection) but not auto-delete: each receive() below is its own consumer
        Queue queue = new Queue(amqp.declareQueue(new Queue("", false, true, false)), false, true, false);
        Binding binding = BindingBuilder.bind(queue).to(new TopicExchange(MediaReady.EXCHANGE)).with(MediaReady.ROUTING_KEY);
        amqp.declareBinding(binding);
        byte[] photo = TestImages.fixture("photo-gps.jpg");

        JsonNode ticket = ticket(TestTokens.buyer(), "REVIEW", "image/jpeg", photo.length);
        String id = ticket.get("id").asText();
        assertThat(put(ticket, "image/jpeg", photo).statusCode()).isEqualTo(200);
        assertThat(exists("incoming/" + id)).isTrue();

        String confirmed = mvc.perform(post("/api/media/" + id + "/confirm").header("Authorization", TestTokens.bearer(TestTokens.buyer())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("READY"))
            .andExpect(jsonPath("$.width").value(480))   // stored upright: EXIF orientation 6 applied
            .andExpect(jsonPath("$.height").value(640))
            .andReturn().getResponse().getContentAsString();

        // the stored copy is clean and the raw upload is gone
        assertThat(exists("incoming/" + id)).isFalse();
        ResponseBytes<GetObjectResponse> stored = s3.getObjectAsBytes(b -> b.bucket(BUCKET).key("media/" + id + ".jpg"));
        assertThat(new String(stored.asByteArray(), StandardCharsets.ISO_8859_1)).doesNotContain(TestImages.MARKER).doesNotContain("Exif");

        // imgproxy renders the signed thumbnail from the private object, as WebP for a browser that accepts it
        String thumb = json.readTree(confirmed).get("urls").get("thumb").asText();
        HttpResponse<byte[]> image = http.send(HttpRequest.newBuilder(URI.create(imgproxyUrl() + thumb))
                .header("Accept", "image/webp,image/*").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(image.statusCode()).isEqualTo(200);
        assertThat(image.headers().firstValue("Content-Type")).hasValue("image/webp");
        var decoded = ImageIO.read(new ByteArrayInputStream(image.body()));
        assertThat(decoded.getWidth()).isEqualTo(320);
        assertThat(decoded.getHeight()).isEqualTo(320);

        // a tampered size is refused by imgproxy
        HttpResponse<byte[]> forged = http.send(HttpRequest.newBuilder(URI.create(imgproxyUrl()
                + thumb.replace("rs:fill:320:320", "rs:fill:4000:4000"))).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(forged.statusCode()).isEqualTo(403);

        // the outbox published MediaReady (other tests' events share the exchange: wait for ours)
        MediaReady ready = null;
        long deadline = System.currentTimeMillis() + 10_000;
        while (ready == null && System.currentTimeMillis() < deadline) {
            if (rabbit.receiveAndConvert(queue.getName(), 1_000) instanceof MediaReady e && e.mediaId().equals(id)) {
                ready = e;
            }
        }
        assertThat(ready).as("MediaReady for " + id).isNotNull();
        assertThat(ready.ownerId()).isEqualTo(TestTokens.BUYER_ID);
        assertThat(ready.purpose()).isEqualTo("REVIEW");
        assertThat(ready.width()).isEqualTo(480);
        assertThat(ready.contentType()).isEqualTo("image/jpeg");

        // public review photo: anyone may read it
        mvc.perform(get("/api/media/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.urls.card").exists());
    }

    @Test
    void theSignedUrlOnlyTakesTheDeclaredSizeAndType() throws Exception {
        byte[] photo = TestImages.jpeg(200, 200);
        JsonNode ticket = ticket(TestTokens.buyer(), "AVATAR", "image/jpeg", photo.length);
        String id = ticket.get("id").asText();

        byte[] bigger = TestImages.concat(photo, new byte[1024]);
        assertThat(put(ticket, "image/jpeg", bigger).statusCode()).isEqualTo(403);
        assertThat(put(ticket, "image/png", photo).statusCode()).isEqualTo(403);
        assertThat(exists("incoming/" + id)).isFalse();

        assertThat(put(ticket, "image/jpeg", photo).statusCode()).isEqualTo(200);
    }

    @Test
    void anSvgWithAScriptIsRejectedAndRemoved() throws Exception {
        byte[] svg = TestImages.fixture("script.svg");
        JsonNode ticket = ticket(TestTokens.buyer(), "REVIEW", "image/png", svg.length);
        String id = ticket.get("id").asText();
        assertThat(put(ticket, "image/png", svg).statusCode()).isEqualTo(200); // the store can't tell

        mvc.perform(post("/api/media/" + id + "/confirm").header("Authorization", TestTokens.bearer(TestTokens.buyer())))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.message").value("Only JPEG, PNG and WebP images are accepted"));

        assertThat(media(id).getStatus()).isEqualTo(EMediaStatus.REJECTED);
        assertThat(exists("incoming/" + id)).isFalse();
        assertThat(exists("media/" + id + ".jpg")).isFalse();
    }

    @Test
    void someoneElseCanNeitherConfirmNorAttachAnUploadAndAttachedMediaIsProtected() throws Exception {
        byte[] photo = TestImages.jpeg(300, 300);
        JsonNode ticket = ticket(TestTokens.seller(), "LISTING", "image/jpeg", photo.length);
        String id = ticket.get("id").asText();
        put(ticket, "image/jpeg", photo);

        mvc.perform(post("/api/media/" + id + "/confirm").header("Authorization", TestTokens.bearer(TestTokens.otherSeller())))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/media/" + id + "/confirm").header("Authorization", TestTokens.bearer(TestTokens.seller())))
            .andExpect(status().isOk());

        String attach = "{\"ownerId\":\"%s\",\"purpose\":\"LISTING\",\"ids\":[\"" + id + "\"],\"attachedTo\":\"listing:%s\"}";
        mvc.perform(post("/internal/media/attach").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content(attach.formatted(TestTokens.OTHER_SELLER_ID, "p-9")))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/media/attach").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content(attach.formatted(TestTokens.SELLER_ID, "p-1")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].id").value(id))
            .andExpect(jsonPath("$[0].width").value(300))
            .andExpect(jsonPath("$[0].urls.card").value(org.hamcrest.Matchers.startsWith("/img/")));
        // in use: neither another listing nor a delete can take it
        mvc.perform(post("/internal/media/attach").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content(attach.formatted(TestTokens.SELLER_ID, "p-2")))
            .andExpect(status().isConflict());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/media/" + id)
                .header("Authorization", TestTokens.bearer(TestTokens.seller())))
            .andExpect(status().isConflict());
        // released by the listing: deleted, objects gone
        mvc.perform(post("/internal/media/detach").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[\"" + id + "\"],\"attachedTo\":\"listing:p-1\"}"))
            .andExpect(status().isNoContent());
        assertThat(media(id).getStatus()).isEqualTo(EMediaStatus.DELETED);
        assertThat(exists("media/" + id + ".jpg")).isFalse();
    }

    /** PLAN.md 9.2: evidence is not public, is attached only for its purpose, and its owner can't take it back. */
    @Test
    void disputePhotosArePrivateAndCannotBeDeletedWhileUsed() throws Exception {
        byte[] photo = TestImages.jpeg(100, 100);
        JsonNode ticket = ticket(TestTokens.buyer(), "DISPUTE", "image/jpeg", photo.length);
        String id = ticket.get("id").asText();
        put(ticket, "image/jpeg", photo);
        String owner = TestTokens.bearer(TestTokens.buyer());
        mvc.perform(post("/api/media/" + id + "/confirm").header("Authorization", owner)).andExpect(status().isOk());

        mvc.perform(get("/api/media/" + id).header("Authorization", owner)).andExpect(status().isOk());
        mvc.perform(get("/api/media/" + id).header("Authorization", TestTokens.bearer(TestTokens.seller()))).andExpect(status().isNotFound());
        mvc.perform(get("/api/media/" + id)).andExpect(status().is4xxClientError());

        String attach = "{\"ownerId\":\"" + TestTokens.BUYER_ID + "\",\"purpose\":\"%s\",\"ids\":[\"" + id + "\"],\"attachedTo\":\"%s\"}";
        mvc.perform(post("/internal/media/attach").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content(attach.formatted("REVIEW", "review:r-1"))).andExpect(status().isBadRequest());
        mvc.perform(post("/internal/media/attach").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content(attach.formatted("DISPUTE", "dispute:o-1"))).andExpect(status().isOk());
        mvc.perform(delete("/api/media/" + id).header("Authorization", owner)).andExpect(status().isConflict());
    }

    @Test
    void unconfirmedUploadsExpireAndAreDeleted() throws Exception {
        byte[] photo = TestImages.jpeg(100, 100);
        JsonNode ticket = ticket(TestTokens.buyer(), "CHAT", "image/jpeg", photo.length);
        String id = ticket.get("id").asText();
        put(ticket, "image/jpeg", photo);
        mongo.updateFirst(Query.query(Criteria.where("_id").is(id)),
                new Update().set("uploadExpiresAt", Instant.now().minus(Duration.ofMinutes(1))), Media.class);

        assertThat(service.expireStaleUploads()).isGreaterThanOrEqualTo(1);

        assertThat(media(id).getStatus()).isEqualTo(EMediaStatus.EXPIRED);
        assertThat(exists("incoming/" + id)).isFalse();
        mvc.perform(post("/api/media/" + id + "/confirm").header("Authorization", TestTokens.bearer(TestTokens.buyer())))
            .andExpect(status().isConflict());
    }

    @Test
    void imgproxyNeverServesARawUploadEvenWithAValidSignature() throws Exception {
        byte[] photo = TestImages.fixture("photo-gps.jpg");
        JsonNode ticket = ticket(TestTokens.buyer(), "REVIEW", "image/jpeg", photo.length);
        put(ticket, "image/jpeg", photo);

        String raw = imgproxy.forObject("incoming/" + ticket.get("id").asText()).get("full");
        HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(URI.create(imgproxyUrl() + raw)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertThat(response.statusCode()).isNotEqualTo(200);
    }

    @Test
    void theBucketDeletesForgottenUploadsByItselfAsABackstop() {
        var rules = s3.getBucketLifecycleConfiguration(b -> b.bucket(BUCKET)).rules();
        assertThat(rules).anySatisfy(rule -> {
            assertThat(rule.filter().prefix()).isEqualTo("incoming/");
            assertThat(rule.expiration().days()).isEqualTo(1);
        });
    }
}
