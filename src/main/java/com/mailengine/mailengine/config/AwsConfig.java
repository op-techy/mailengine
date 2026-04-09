package com.mailengine.mailengine.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.ses.SesClient;

@Configuration
public class AwsConfig {

    // Reads from aws.region in application.yaml, defaults to us-east-1 if not set
    @Value("${aws.region:us-east-1}")
    private String region;

    private DefaultCredentialsProvider credentialsProvider() {
        return DefaultCredentialsProvider.create();
    }

    // S3 client — used by S3Service for storing uploaded images and CSV files
    @Bean
    public S3Client s3Client() {
        return S3Client.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.create())
                .build();
    }

    // SES client — used by SesEmailSender for sending campaign emails
    @Bean
    public SesClient sesClient() {
        return SesClient.builder()
                .region(Region.of(region))
                .credentialsProvider(credentialsProvider())
                .build();
    }
}