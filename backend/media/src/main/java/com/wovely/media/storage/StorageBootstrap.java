package com.wovely.media.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketLifecycleConfiguration;
import software.amazon.awssdk.services.s3.model.ExpirationStatus;
import software.amazon.awssdk.services.s3.model.LifecycleExpiration;
import software.amazon.awssdk.services.s3.model.LifecycleRule;
import software.amazon.awssdk.services.s3.model.LifecycleRuleFilter;

/**
 * Applies the bucket lifecycle rule at start-up (idempotent): anything still under {@code incoming/} after a day
 * is deleted by the store itself. Lifecycle rules count in whole days, so the 1-hour limit for unconfirmed uploads
 * is enforced by {@code MediaService#expireStaleUploads}; this rule is the backstop if that job ever misses one.
 * The bucket and its key are created by Garage ({@code --default-bucket}); disable this with
 * {@code MEDIA_STORAGE_CONFIGURE=false} where an operator manages the bucket.
 */
@Component
@ConditionalOnProperty(name = "media.storage.configure", havingValue = "true", matchIfMissing = true)
public class StorageBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StorageBootstrap.class);
    static final String INCOMING_RULE = "expire-unconfirmed-uploads";

    private final S3Client s3;
    private final ObjectStore store;

    public StorageBootstrap(S3Client s3, ObjectStore store) {
        this.s3 = s3;
        this.store = store;
    }

    @Override
    public void run(ApplicationArguments args) {
        LifecycleRule rule = LifecycleRule.builder()
                .id(INCOMING_RULE)
                .filter(LifecycleRuleFilter.builder().prefix(MediaKeys.INCOMING_PREFIX).build())
                .expiration(LifecycleExpiration.builder().days(1).build())
                .status(ExpirationStatus.ENABLED)
                .build();
        s3.putBucketLifecycleConfiguration(b -> b.bucket(store.bucket())
                .lifecycleConfiguration(BucketLifecycleConfiguration.builder().rules(rule).build()));
        log.info("Lifecycle rule '{}' applied to bucket {}", INCOMING_RULE, store.bucket());
    }
}
