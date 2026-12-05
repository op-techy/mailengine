package com.mailengine.mailengine.service;

import com.mailengine.mailengine.exception.NotConfiguredException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.util.UUID;

/**
 * Service for handling file uploads to AWS S3.
 * Only activated when the 'mock-email' profile is NOT active.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class S3Service {

    private final S3Client s3Client;

    @Value("${aws.s3.bucket:}")
    private String bucketName;

    @Value("${aws.region}")
    private String region;

    /**
     * Stores bytes in S3 under a random name and returns the public URL.
     *
     * @param contentType served as the object's Content-Type; the caller decides it, never the uploading client
     * @param extension   the file extension for the key, e.g. ".png"
     * @param folder      the folder path within the bucket (e.g., "templates/images")
     */
    /** @throws NotConfiguredException (503) if no bucket is set, so callers can say so before doing any work */
    public void requireConfigured() {
        if (bucketName == null || bucketName.isBlank()) {
            throw new NotConfiguredException("File uploads are not configured on this server (AWS_S3_BUCKET is not set)");
        }
    }

    public String uploadBytes(byte[] data, String contentType, String extension, String folder) {
        requireConfigured();
        String key = folder + "/" + UUID.randomUUID() + extension;
        try {
            PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                    .bucket(bucketName)
                    .key(key)
                    .contentType(contentType)
                    .contentDisposition("inline")
                    .build();

            s3Client.putObject(putObjectRequest, RequestBody.fromBytes(data));
            log.info("File uploaded to S3: {}", key);

            return getPublicUrl(key);
        } catch (S3Exception e) {
            log.error("S3 upload failed", e);
            throw new RuntimeException("S3 upload failed: " + e.awsErrorDetails().errorMessage(), e);
        }
    }

    /**
     * Deletes a file from S3.
     *
     * @param fileUrl the public URL of the file to delete
     */
    public void deleteFile(String fileUrl) {
        String key = extractKeyFromUrl(fileUrl);
        DeleteObjectRequest deleteObjectRequest = DeleteObjectRequest.builder()
                .bucket(bucketName)
                .key(key)
                .build();

        s3Client.deleteObject(deleteObjectRequest);
        log.info("File deleted from S3: {}", key);
    }

    private String getPublicUrl(String key) {
        return String.format("https://%s.s3.%s.amazonaws.com/%s", bucketName, region, key);
    }

    /** The object key of a public URL such as {@code https://bucket.s3.region.amazonaws.com/folder/file.jpg}. */
    private String extractKeyFromUrl(String fileUrl) {
        String prefix = String.format("https://%s.s3.%s.amazonaws.com/", bucketName, region);
        if (fileUrl.startsWith(prefix)) {
            return fileUrl.substring(prefix.length());
        }
        throw new IllegalArgumentException("Invalid S3 URL: " + fileUrl);
    }
}