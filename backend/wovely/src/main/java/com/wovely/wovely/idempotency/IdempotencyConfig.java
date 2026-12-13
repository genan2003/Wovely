package com.wovely.wovely.idempotency;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.responses.ApiResponse;

/** Registers {@link IdempotencyFilter} behind Spring Security's filter chain (order -100). */
@Configuration
public class IdempotencyConfig {

    @Bean
    IdempotencyStore idempotencyStore(StringRedisTemplate redis) {
        return new IdempotencyStore(redis);
    }

    @Bean
    FilterRegistrationBean<IdempotencyFilter> idempotencyFilter(IdempotencyStore store) {
        FilterRegistrationBean<IdempotencyFilter> reg = new FilterRegistrationBean<>(new IdempotencyFilter(store));
        IdempotencyFilter.PATHS.forEach(reg::addUrlPatterns);
        reg.setOrder(0);
        return reg;
    }

    /** A filter is invisible to springdoc, so the header and its answers are described here. */
    @Bean
    OpenApiCustomizer idempotencyKeyDocs() {
        return api -> IdempotencyFilter.PATHS.forEach(path -> {
            Operation post = api.getPaths().get(path).getPost();
            post.addParametersItem(new HeaderParameter().name(IdempotencyFilter.KEY_HEADER).required(false)
                    .description("Makes the request safe to repeat for 24 h: a repeat with the same key and body gets the "
                            + "first response, with " + IdempotencyFilter.REPLAYED_HEADER + ": true")
                    .schema(new StringSchema().minLength(16).maxLength(128).pattern("[A-Za-z0-9_-]+")));
            post.getResponses().putIfAbsent("409", new ApiResponse().description(
                    "Conflict with the current state; with Retry-After, the first request with this key is still running"));
            post.getResponses().putIfAbsent("422", new ApiResponse().description(
                    "The " + IdempotencyFilter.KEY_HEADER + " was already used for a different request"));
        });
    }
}
