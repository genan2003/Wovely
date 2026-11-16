package com.wovely.media.services;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.wovely.media.support.TestProps;

/** PLAN.md 8.1 — URLs imgproxy accepts, and nothing else. */
class ImgproxyUrlsTest {

    private final ImgproxyUrls urls = new ImgproxyUrls(TestProps.props()); // key "secret", salt "hello"

    @Test
    void signsExactlyLikeTheImgproxyDocumentation() {
        // https://docs.imgproxy.net/usage/signing_url
        String path = "/rs:fill:300:400:0/g:sm/aHR0cDovL2V4YW1w/bGUuY29tL2ltYWdl/cy9jdXJpb3NpdHku/anBn.png";
        assertThat(urls.sign(path)).isEqualTo("oKfUtW34Dvo2BGQehJFR4Nr0_rIjOtdtzJ3QFsUcXH8");
    }

    @Test
    void everyVariantIsASameOriginSignedUrlForThePrivateObject() {
        var all = urls.forObject("media/abc.jpg");

        assertThat(all).containsOnlyKeys("thumb", "card", "full");
        String thumb = all.get("thumb");
        assertThat(thumb).startsWith("/img/").contains("/rs:fill:320:320/g:sm/");
        String source = thumb.substring(thumb.lastIndexOf('/') + 1);
        assertThat(new String(Base64.getUrlDecoder().decode(source), StandardCharsets.UTF_8))
            .isEqualTo("s3://wovely-media/media/abc.jpg");
        String signature = thumb.split("/")[2];
        assertThat(signature).isEqualTo(urls.sign(thumb.substring(("/img/" + signature).length())));
    }

    @Test
    void changingTheSizeInvalidatesTheSignature() {
        String card = urls.forObject("media/abc.jpg").get("card");
        String tampered = card.replace("rs:fit:640:640", "rs:fit:6400:6400");
        String signature = card.split("/")[2];
        assertThat(urls.sign(tampered.substring(("/img/" + signature).length()))).isNotEqualTo(signature);
    }
}
