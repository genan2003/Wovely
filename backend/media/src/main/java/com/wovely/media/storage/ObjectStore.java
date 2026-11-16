package com.wovely.media.storage;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.wovely.media.config.MediaProperties;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/** The few object operations the media service needs, against its one bucket (ADR 0006). */
@Component
public class ObjectStore {

    /** A PUT the browser may make once: URL plus the headers it must send unchanged (they are signed). */
    public record PresignedUpload(String url, String contentType) {
    }

    private final S3Client s3;
    private final S3Presigner presigner;
    private final String bucket;

    public ObjectStore(S3Client s3, S3Presigner presigner, MediaProperties props) {
        this.s3 = s3;
        this.presigner = presigner;
        this.bucket = props.bucket();
    }

    /**
     * Content-Type and Content-Length are part of the signature, so the store refuses a body of another size or
     * type than the one declared — the size limit holds before a single byte reaches us.
     */
    public PresignedUpload presignPut(String key, String contentType, long contentLength, Duration ttl) {
        PutObjectRequest put = PutObjectRequest.builder().bucket(bucket).key(key)
                .contentType(contentType).contentLength(contentLength).build();
        var signed = presigner.presignPutObject(PutObjectPresignRequest.builder()
                .signatureDuration(ttl).putObjectRequest(put).build());
        return new PresignedUpload(signed.url().toString(), contentType);
    }

    /** Size of the object, or empty if nothing was uploaded under that key. */
    public Optional<Long> size(String key) {
        try {
            return Optional.of(s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()).contentLength());
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Reads at most {@code maxBytes}; one more byte than that means the object is too large. */
    public byte[] read(String key, long maxBytes) throws IOException {
        try (InputStream in = s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build())) {
            return in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
        }
    }

    public void write(String key, byte[] bytes, String contentType) {
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType)
                .contentLength((long) bytes.length).build(), RequestBody.fromBytes(bytes));
    }

    /** Idempotent: deleting a missing key is not an error in S3. */
    public void delete(String key) {
        if (key != null) {
            s3.deleteObject(b -> b.bucket(bucket).key(key));
        }
    }

    public String bucket() {
        return bucket;
    }
}
