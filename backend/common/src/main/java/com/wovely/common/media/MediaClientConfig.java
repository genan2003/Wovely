package com.wovely.common.media;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.wovely.common.web.InternalHttpClientConfig;

/** A {@link MediaClient} for services that set {@code wovely.media.internal-url} (products, core). */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("wovely.media.internal-url")
public class MediaClientConfig {

    @Bean
    @ConditionalOnMissingBean
    MediaClient mediaClient(@Value("${wovely.media.internal-url}") String url,
            @Value("${wovely.internal.apiKey:}") String apiKey,
            @Value("${wovely.internal.connectTimeoutMs:2000}") long connectMs,
            @Value("${wovely.media.read-timeout-ms:30000}") long readMs) {
        // own client: an import downloads, decodes and re-encodes a photo, far longer than the shared 5 s timeout
        return new MediaClient(InternalHttpClientConfig.internalClient(apiKey, connectMs, readMs), url);
    }
}
