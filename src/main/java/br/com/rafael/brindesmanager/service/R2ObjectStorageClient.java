package br.com.rafael.brindesmanager.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.net.URI;

@Service
public class R2ObjectStorageClient implements ObjectStorageClient {

    private static final Logger log = LoggerFactory.getLogger(R2ObjectStorageClient.class);

    private final S3Client s3Client;
    private final String bucket;
    private final String publicBaseUrl;
    private final boolean configured;

    public R2ObjectStorageClient(
            @Value("${app.r2.access-key-id:}") String accessKeyId,
            @Value("${app.r2.secret-access-key:}") String secretAccessKey,
            @Value("${app.r2.endpoint:}") String endpoint,
            @Value("${app.r2.public-url:}") String publicUrl,
            @Value("${app.r2.bucket:brindes-manager-images}") String bucket,
            @Value("${app.r2.region:auto}") String region) {
        this.bucket = bucket == null ? "" : bucket.trim();
        String trimmedPublic = publicUrl == null ? "" : publicUrl.trim();
        this.publicBaseUrl = trimmedPublic.endsWith("/")
                ? trimmedPublic.substring(0, trimmedPublic.length() - 1)
                : trimmedPublic;

        boolean hasAll = !isBlank(accessKeyId) && !isBlank(secretAccessKey)
                && !isBlank(endpoint) && !isBlank(this.publicBaseUrl) && !isBlank(this.bucket);
        this.configured = hasAll;

        if (hasAll) {
            this.s3Client = S3Client.builder()
                    .endpointOverride(URI.create(endpoint.trim()))
                    .region(Region.of(isBlank(region) ? "auto" : region.trim()))
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create(accessKeyId.trim(), secretAccessKey.trim())))
                    .serviceConfiguration(S3Configuration.builder()
                            .pathStyleAccessEnabled(true)
                            .chunkedEncodingEnabled(false)
                            .build())
                    .build();
        } else {
            this.s3Client = null;
        }
    }

    @Override
    public boolean isConfigured() {
        return configured;
    }

    @Override
    public String putPublicObject(String objectKey, byte[] content, String contentType) {
        requireConfigured();
        try {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .contentType(contentType)
                    .cacheControl("public, max-age=31536000, immutable")
                    .build();
            s3Client.putObject(request, RequestBody.fromBytes(content));
            return publicBaseUrl + "/" + objectKey;
        } catch (Exception ex) {
            log.error("Failed to upload image object '{}' to R2 bucket '{}': {}", objectKey, bucket, ex.getMessage());
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Não foi possível armazenar a imagem no momento. Tente novamente em instantes."
            );
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        requireConfigured();
        try {
            DeleteObjectRequest request = DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .build();
            s3Client.deleteObject(request);
        } catch (Exception ex) {
            log.error("Failed to delete image object '{}' from R2 bucket '{}': {}", objectKey, bucket, ex.getMessage());
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Não foi possível remover a imagem do armazenamento no momento."
            );
        }
    }

    private void requireConfigured() {
        if (!configured || s3Client == null) {
            log.error("Cloudflare R2 storage credentials/configuration are incomplete.");
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Armazenamento de imagens não configurado neste ambiente."
            );
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
