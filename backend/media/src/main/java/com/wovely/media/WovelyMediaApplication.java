package com.wovely.media;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Media service (PLAN.md 8.1, ADR 0006): pre-signed uploads to Garage, validation, imgproxy URLs. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class WovelyMediaApplication {

    public static void main(String[] args) {
        SpringApplication.run(WovelyMediaApplication.class, args);
    }
}
