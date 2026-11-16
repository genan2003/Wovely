package com.wovely.media.services;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

import com.wovely.media.config.MediaProperties;

/**
 * Signed imgproxy URLs (PLAN.md 8.1). imgproxy only renders URLs signed with the shared key and salt, so nobody
 * can make it fetch other sources or render arbitrary sizes. The source is the private {@code s3://} object; the
 * browser never sees the store. URLs carry no extension: imgproxy picks WebP/AVIF from the Accept header.
 *
 * <p>Signature = base64url(HMAC-SHA256(key, salt + path)), see https://docs.imgproxy.net/usage/signing_url.
 */
@Component
public class ImgproxyUrls {

    /** Renditions every ready image offers; the names are part of the API. */
    public static final Map<String, String> VARIANTS = variants();

    private final byte[] key;
    private final byte[] salt;
    private final String prefix;
    private final String bucket;

    public ImgproxyUrls(MediaProperties props) {
        this.key = HexFormat.of().parseHex(props.imgproxy().key());
        this.salt = HexFormat.of().parseHex(props.imgproxy().salt());
        this.prefix = props.imgproxy().pathPrefix().replaceAll("/+$", "");
        this.bucket = props.bucket();
    }

    private static Map<String, String> variants() {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("thumb", "rs:fill:320:320/g:sm");
        v.put("card", "rs:fit:640:640");
        v.put("full", "rs:fit:1600:1600");
        return java.util.Collections.unmodifiableMap(v);
    }

    /** Same-origin URL for every variant of the stored object. */
    public Map<String, String> forObject(String objectKey) {
        Map<String, String> urls = new LinkedHashMap<>();
        VARIANTS.forEach((name, options) -> urls.put(name, url(options, objectKey)));
        return urls;
    }

    String url(String processingOptions, String objectKey) {
        String source = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("s3://" + bucket + "/" + objectKey).getBytes(StandardCharsets.UTF_8));
        String path = "/" + processingOptions + "/" + source;
        return prefix + "/" + sign(path) + path;
    }

    String sign(String path) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(salt);
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(path.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
