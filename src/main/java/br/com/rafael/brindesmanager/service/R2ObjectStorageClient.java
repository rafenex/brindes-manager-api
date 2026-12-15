package br.com.rafael.brindesmanager.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

@Service
public class R2ObjectStorageClient implements ObjectStorageClient {

    private static final Logger log = LoggerFactory.getLogger(R2ObjectStorageClient.class);

    private final S3Client s3Client;
    private final String bucket;
    private final String publicBaseUrl;
    private final boolean r2Configured;
    private final boolean localFallbackActive;
    private final Path localRoot;
    private final String localPublicBaseUrl;

    @Autowired
    public R2ObjectStorageClient(
            @Value("${app.r2.access-key-id:}") String accessKeyId,
            @Value("${app.r2.secret-access-key:}") String secretAccessKey,
            @Value("${app.r2.endpoint:}") String endpoint,
            @Value("${app.r2.public-url:}") String publicUrl,
            @Value("${app.r2.bucket:brindes-manager-images}") String bucket,
            @Value("${app.r2.region:auto}") String region,
            @Value("${app.storage.local-fallback-enabled:false}") boolean localFallbackEnabled,
            @Value("${app.storage.local-dir:./storage/images}") String localDir,
            @Value("${app.storage.local-public-base-url:http://localhost:8080/api/public/storage}") String localPublicBaseUrl) {
        this.bucket = bucket == null ? "" : bucket.trim();
        String trimmedPublic = publicUrl == null ? "" : publicUrl.trim();
        this.publicBaseUrl = trimmedPublic.endsWith("/")
                ? trimmedPublic.substring(0, trimmedPublic.length() - 1)
                : trimmedPublic;

        boolean hasAll = !isBlank(accessKeyId) && !isBlank(secretAccessKey)
                && !isBlank(endpoint) && !isBlank(this.publicBaseUrl) && !isBlank(this.bucket);
        this.r2Configured = hasAll;

        String trimmedLocalUrl = localPublicBaseUrl == null ? "" : localPublicBaseUrl.trim();
        this.localPublicBaseUrl = trimmedLocalUrl.endsWith("/")
                ? trimmedLocalUrl.substring(0, trimmedLocalUrl.length() - 1)
                : trimmedLocalUrl;
        this.localRoot = Path.of(isBlank(localDir) ? "./storage/images" : localDir.trim())
                .toAbsolutePath()
                .normalize();
        this.localFallbackActive = !hasAll && localFallbackEnabled && !isBlank(this.localPublicBaseUrl);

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
            if (this.localFallbackActive) {
                log.info("Cloudflare R2 not configured; using local disk image storage fallback at '{}'", this.localRoot);
            }
        }
    }

    @Override
    public boolean isConfigured() {
        return r2Configured || localFallbackActive;
    }

    @Override
    public String putPublicObject(String objectKey, byte[] content, String contentType) {
        if (r2Configured && s3Client != null) {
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
        if (localFallbackActive) {
            Path target = resolveSafeLocalPath(objectKey);
            try {
                Files.createDirectories(target.getParent());
                Files.write(target, content);
                return localPublicBaseUrl + "/" + normalizeObjectKey(objectKey);
            } catch (IOException ex) {
                log.error("Failed to store local fallback image '{}': {}", objectKey, ex.getMessage());
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Não foi possível armazenar a imagem localmente."
                );
            }
        }
        requireConfigured();
        throw new IllegalStateException("Unreachable");
    }

    @Override
    public void deleteObject(String objectKey) {
        if (r2Configured && s3Client != null) {
            try {
                DeleteObjectRequest request = DeleteObjectRequest.builder()
                        .bucket(bucket)
                        .key(objectKey)
                        .build();
                s3Client.deleteObject(request);
                return;
            } catch (Exception ex) {
                log.error("Failed to delete image object '{}' from R2 bucket '{}': {}", objectKey, bucket, ex.getMessage());
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Não foi possível remover a imagem do armazenamento no momento."
                );
            }
        }
        if (localFallbackActive) {
            Path target = resolveSafeLocalPath(objectKey);
            try {
                Files.deleteIfExists(target);
                return;
            } catch (IOException ex) {
                log.warn("Failed to delete local fallback image '{}': {}", objectKey, ex.getMessage());
                return;
            }
        }
        requireConfigured();
    }

    @Override
    public Optional<byte[]> readLocalObject(String publicUrl) {
        if (!localFallbackActive || isBlank(publicUrl)) {
            return Optional.empty();
        }
        String prefix = localPublicBaseUrl + "/";
        String trimmed = publicUrl.trim();
        if (!trimmed.startsWith(prefix)) {
            return Optional.empty();
        }
        String key = trimmed.substring(prefix.length());
        return readLocalObjectByKey(key);
    }

    @Override
    public Optional<byte[]> readLocalObjectByKey(String objectKey) {
        if (!localFallbackActive || isBlank(objectKey)) {
            return Optional.empty();
        }
        try {
            Path target = resolveSafeLocalPath(objectKey);
            if (!Files.isRegularFile(target)) {
                return Optional.empty();
            }
            return Optional.of(Files.readAllBytes(target));
        } catch (Exception ex) {
            log.warn("Failed to read local fallback image '{}': {}", objectKey, ex.getMessage());
            return Optional.empty();
        }
    }

    private Path resolveSafeLocalPath(String objectKey) {
        String normalizedKey = normalizeObjectKey(objectKey);
        if (normalizedKey.isEmpty() || normalizedKey.contains("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chave de imagem inválida.");
        }
        Path resolved = localRoot.resolve(normalizedKey).normalize();
        if (!resolved.startsWith(localRoot)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Caminho de imagem inválido.");
        }
        return resolved;
    }

    private static String normalizeObjectKey(String key) {
        if (key == null) {
            return "";
        }
        String cleaned = key.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        return cleaned;
    }

    private void requireConfigured() {
        log.error("Cloudflare R2 storage credentials/configuration are incomplete.");
        throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Armazenamento de imagens não configurado neste ambiente."
        );
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
