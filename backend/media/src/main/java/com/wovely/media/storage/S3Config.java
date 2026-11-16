package com.wovely.media.storage;

import java.net.URI;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.wovely.media.config.MediaProperties;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * S3 clients for Garage (ADR 0006): path-style addressing (no bucket subdomains) and checksums only where the
 * API requires them — the SDK's default extra CRC headers are an AWS extension other stores may refuse.
 */
@Configuration
public class S3Config {

    @Bean(destroyMethod = "close")
    S3Client s3Client(MediaProperties props) {
        return S3Client.builder()
                .endpointOverride(URI.create(props.s3().endpoint()))
                .region(Region.of(props.s3().region()))
                .credentialsProvider(credentials(props))
                .forcePathStyle(true)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    /** Signs URLs for the browser's origin, not the internal endpoint. */
    @Bean(destroyMethod = "close")
    S3Presigner s3Presigner(MediaProperties props) {
        return S3Presigner.builder()
                .endpointOverride(URI.create(props.s3().publicEndpoint()))
                .region(Region.of(props.s3().region()))
                .credentialsProvider(credentials(props))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }

    private static StaticCredentialsProvider credentials(MediaProperties props) {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(props.s3().accessKey(), props.s3().secretKey()));
    }
}
