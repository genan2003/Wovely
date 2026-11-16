package com.wovely.media.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import com.wovely.common.error.ApiException;
import com.wovely.media.support.TestProps;

/** PLAN.md 7.2 — the import can't be turned into a server-side request forgery. */
class ImageFetcherTest {

    private final ImageFetcher fetcher = new ImageFetcher(TestProps.props(), "images.unsplash.com, Example.org");

    @Test
    void allowsHttpsOnTheListedHosts() {
        assertThat(fetcher.allowed("https://images.unsplash.com/photo-1?w=800").getHost()).isEqualTo("images.unsplash.com");
        assertThat(fetcher.allowed("https://example.org/a.jpg")).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://images.unsplash.com/photo-1",          // not https
        "https://images.unsplash.com.evil.io/x",       // lookalike host
        "https://evil.io/?u=https://images.unsplash.com/x",
        "https://169.254.169.254/latest/meta-data/",   // cloud metadata
        "https://localhost/x", "https://media:8084/internal/media/import",
        "https://user@images.unsplash.com/x",          // userinfo
        "https://images.unsplash.com:8443/x",          // other port
        "file:///etc/passwd", "gopher://images.unsplash.com/x", "not a url", "" })
    void refusesEverythingElse(String url) {
        assertThatThrownBy(() -> fetcher.allowed(url)).isInstanceOf(ApiException.class);
    }

    @Test
    void anEmptyAllowlistAllowsNothing() {
        ImageFetcher closed = new ImageFetcher(TestProps.props(), "");
        assertThatThrownBy(() -> closed.allowed("https://images.unsplash.com/x")).isInstanceOf(ApiException.class);
    }
}
