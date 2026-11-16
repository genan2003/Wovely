package com.wovely.media.support;

import java.time.Duration;

import com.wovely.media.config.MediaProperties;

public final class TestProps {

    public static final long MAX_BYTES = 8L * 1024 * 1024;

    private TestProps() {
    }

    /** Same limits as application.properties; imgproxy key/salt = the docs' example ("secret"/"hello"). */
    public static MediaProperties props() {
        return new MediaProperties("wovely-media", MAX_BYTES, Duration.ofMinutes(15), Duration.ofHours(1), 20,
                new MediaProperties.Image(64, 10_000, 50_000_000, 0.9f),
                new MediaProperties.S3("http://garage:3900", "http://localhost:4200", "garage", "GK00", "secret"),
                new MediaProperties.Imgproxy("736563726574", "68656c6c6f", "/img"));
    }
}
