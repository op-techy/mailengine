package com.mailengine.mailengine.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.ses.SesClient;

/**
 * Configures AWS SDK clients for S3 (file storage) and SES (email sending).
 *
 * <p>Both clients are registered as Spring beans so they can be injected wherever
 * needed — {@code S3Service} uses {@code S3Client} and {@code SesEmailSender}
 * uses {@code SesClient}.
 *
 * <p>Credentials are read from environment variables (via {@code .env}) rather
 * than being hardcoded. Never commit real AWS credentials to version control.
 *
 * <p>Required environment variables:
 * <pre>
 *   AWS_REGION          — e.g. eu-west-1 or us-east-1
 *   AWS_ACCESS_KEY_ID   — IAM access key
 *   AWS_SECRET_ACCESS_KEY — IAM secret key
 *   aws.s3.bucket       — S3 bucket name for image/file storage
 * </pre>
 */
@Configuration
public class AwsConfig {

    /** AWS region read from {@code aws.region} property (default: us-east-1). */
    @Value("${aws.region:us-east-1}")
    private String region;

    /** IAM access key ID — sourced from environment variable {@code AWS_ACCESS_KEY_ID}. */
    @Value("${aws.access-key-id:}")
    private String accessKeyId;

    /** IAM secret access key — sourced from environment variable {@code AWS_SECRET_ACCESS_KEY}. */
    @Value("${aws.secret-access-key:}")
    private String secretAccessKey;

    /**
     * Creates and registers an {@link S3Client} bean.
     *
     * <p>Used by {@link com.mailengine.mailengine.service.S3Service} to upload
     * template images and CSV files to the configured S3 bucket.
     *
     * @return a configured {@link S3Client} instance
     */
    @Bean
    public S3Client s3Client() {
        return S3Client.builder()
                .region(Region.of(region))
                // StaticCredentialsProvider uses the explicit key/secret from .env
                .credentialsProvider(credentials())
                .build();
    }

    /**
     * Creates and registers an {@link SesClient} bean.
     *
     * <p>Used by {@link com.mailengine.mailengine.service.SesEmailSender} to send
     * campaign emails and transactional emails through AWS Simple Email Service.
     *
     * @return a configured {@link SesClient} instance
     */
    @Bean
    public SesClient sesClient() {
        return SesClient.builder()
                .region(Region.of(region))
                .credentialsProvider(credentials())
                .build();
    }

    /**
     * The explicit key pair when both are set; otherwise the SDK's default chain (AWS_* env vars, profile,
     * IAM role). The chain is only consulted on the first AWS call, so the app starts without AWS access
     * (e.g. with {@code SPRING_PROFILES_ACTIVE=mock-email}).
     */
    private AwsCredentialsProvider credentials() {
        if (accessKeyId == null || accessKeyId.isBlank() || secretAccessKey == null || secretAccessKey.isBlank()) {
            return DefaultCredentialsProvider.builder().build();
        }
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKeyId, secretAccessKey));
    }
}
