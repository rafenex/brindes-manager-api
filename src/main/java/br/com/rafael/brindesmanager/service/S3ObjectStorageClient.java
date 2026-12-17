package br.com.rafael.brindesmanager.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * Cliente unificado de armazenamento de imagens com suporte a:
 * <ul>
 *     <li><b>local</b>: armazenamento em disco para desenvolvimento local</li>
 *     <li><b>s3</b>: Amazon S3 (reutilizando AWS SDK v2, com credenciais estáticas ou DefaultCredentialsProvider/IAM Role)</li>
 *     <li><b>r2</b>: compatibilidade transitória com Cloudflare R2 para ambientes compartilhados antes da virada</li>
 *     <li><b>auto</b>: prioriza Amazon S3, mantém fallback transitório para R2 e, por fim, disco local se habilitado</li>
 * </ul>
 */
@Service
public class S3ObjectStorageClient implements ObjectStorageClient {

    private static final Logger log = LoggerFactory.getLogger(S3ObjectStorageClient.class);

    enum StorageMode {
        S3,
        R2,
        LOCAL,
        NONE
    }

    private final StorageMode mode;
    private final S3Client s3Client;
    private final boolean ownsS3Client;
    private final String bucket;
    private final String publicBaseUrl;
    private final Path localRoot;
    private final String localPublicBaseUrl;

    @Autowired
    public S3ObjectStorageClient(
            @Value("${app.storage.provider:auto}") String provider,
            @Value("${app.storage.s3.bucket:}") String s3Bucket,
            @Value("${app.storage.s3.region:}") String s3Region,
            @Value("${app.storage.s3.public-url:}") String s3PublicUrl,
            @Value("${app.storage.s3.access-key-id:}") String s3AccessKeyId,
            @Value("${app.storage.s3.secret-access-key:}") String s3SecretAccessKey,
            @Value("${app.storage.s3.endpoint:}") String s3Endpoint,
            @Value("${app.r2.access-key-id:}") String r2AccessKeyId,
            @Value("${app.r2.secret-access-key:}") String r2SecretAccessKey,
            @Value("${app.r2.endpoint:}") String r2Endpoint,
            @Value("${app.r2.public-url:}") String r2PublicUrl,
            @Value("${app.r2.bucket:brindes-manager-images}") String r2Bucket,
            @Value("${app.r2.region:auto}") String r2Region,
            @Value("${app.storage.local-fallback-enabled:false}") boolean localFallbackEnabled,
            @Value("${app.storage.local-dir:./storage/images}") String localDir,
            @Value("${app.storage.local-public-base-url:http://localhost:8080/api/public/storage}") String localPublicBaseUrl) {
        this(
                provider,
                s3Bucket,
                s3Region,
                s3PublicUrl,
                s3AccessKeyId,
                s3SecretAccessKey,
                s3Endpoint,
                r2AccessKeyId,
                r2SecretAccessKey,
                r2Endpoint,
                r2PublicUrl,
                r2Bucket,
                r2Region,
                localFallbackEnabled,
                localDir,
                localPublicBaseUrl,
                null
        );
    }

    S3ObjectStorageClient(
            String provider,
            String s3Bucket,
            String s3Region,
            String s3PublicUrl,
            String s3AccessKeyId,
            String s3SecretAccessKey,
            String s3Endpoint,
            String r2AccessKeyId,
            String r2SecretAccessKey,
            String r2Endpoint,
            String r2PublicUrl,
            String r2Bucket,
            String r2Region,
            boolean localFallbackEnabled,
            String localDir,
            String localPublicBaseUrl,
            S3Client injectedS3Client) {
        String normalizedProvider = isBlank(provider) ? "auto" : provider.trim().toLowerCase(Locale.ROOT);
        this.localPublicBaseUrl = trimTrailingSlash(localPublicBaseUrl);
        this.localRoot = Path.of(isBlank(localDir) ? "./storage/images" : localDir.trim())
                .toAbsolutePath()
                .normalize();

        String cleanS3Bucket = safeTrim(s3Bucket);
        String cleanS3Region = safeTrim(s3Region);
        String cleanS3Endpoint = safeTrim(s3Endpoint);
        String resolvedS3PublicUrl = resolveS3PublicUrl(cleanS3Bucket, cleanS3Region, s3PublicUrl, cleanS3Endpoint);
        boolean s3Ready = !isBlank(cleanS3Bucket) && !isBlank(cleanS3Region) && !isBlank(resolvedS3PublicUrl);

        String cleanR2Bucket = safeTrim(r2Bucket);
        String cleanR2PublicUrl = trimTrailingSlash(r2PublicUrl);
        boolean r2Ready = !isBlank(r2AccessKeyId) && !isBlank(r2SecretAccessKey)
                && !isBlank(r2Endpoint) && !isBlank(cleanR2PublicUrl) && !isBlank(cleanR2Bucket);

        boolean localReady = !isBlank(this.localPublicBaseUrl);

        switch (normalizedProvider) {
            case "local" -> {
                this.mode = localReady ? StorageMode.LOCAL : StorageMode.NONE;
                this.s3Client = null;
                this.ownsS3Client = false;
                this.bucket = "";
                this.publicBaseUrl = "";
                if (this.mode == StorageMode.LOCAL) {
                    log.info("Image storage configured for local disk at '{}'", this.localRoot);
                }
            }
            case "s3" -> {
                if (s3Ready) {
                    this.mode = StorageMode.S3;
                    this.bucket = cleanS3Bucket;
                    this.publicBaseUrl = resolvedS3PublicUrl;
                    this.ownsS3Client = injectedS3Client == null;
                    this.s3Client = injectedS3Client != null
                            ? injectedS3Client
                            : buildAmazonS3Client(cleanS3Region, s3AccessKeyId, s3SecretAccessKey, cleanS3Endpoint);
                    log.info("Image storage configured for Amazon S3 bucket '{}' in region '{}'", this.bucket, cleanS3Region);
                } else {
                    this.mode = StorageMode.NONE;
                    this.s3Client = null;
                    this.ownsS3Client = false;
                    this.bucket = cleanS3Bucket;
                    this.publicBaseUrl = resolvedS3PublicUrl;
                }
            }
            case "r2" -> {
                if (r2Ready) {
                    this.mode = StorageMode.R2;
                    this.bucket = cleanR2Bucket;
                    this.publicBaseUrl = cleanR2PublicUrl;
                    this.ownsS3Client = injectedS3Client == null;
                    this.s3Client = injectedS3Client != null
                            ? injectedS3Client
                            : buildLegacyR2Client(r2Endpoint, r2Region, r2AccessKeyId, r2SecretAccessKey);
                    log.warn("Image storage running in legacy Cloudflare R2 compatibility mode for bucket '{}'", this.bucket);
                } else {
                    this.mode = StorageMode.NONE;
                    this.s3Client = null;
                    this.ownsS3Client = false;
                    this.bucket = cleanR2Bucket;
                    this.publicBaseUrl = cleanR2PublicUrl;
                }
            }
            default -> {
                if (s3Ready) {
                    this.mode = StorageMode.S3;
                    this.bucket = cleanS3Bucket;
                    this.publicBaseUrl = resolvedS3PublicUrl;
                    this.ownsS3Client = injectedS3Client == null;
                    this.s3Client = injectedS3Client != null
                            ? injectedS3Client
                            : buildAmazonS3Client(cleanS3Region, s3AccessKeyId, s3SecretAccessKey, cleanS3Endpoint);
                    log.info("Image storage auto-selected Amazon S3 bucket '{}' in region '{}'", this.bucket, cleanS3Region);
                } else if (r2Ready) {
                    this.mode = StorageMode.R2;
                    this.bucket = cleanR2Bucket;
                    this.publicBaseUrl = cleanR2PublicUrl;
                    this.ownsS3Client = injectedS3Client == null;
                    this.s3Client = injectedS3Client != null
                            ? injectedS3Client
                            : buildLegacyR2Client(r2Endpoint, r2Region, r2AccessKeyId, r2SecretAccessKey);
                    log.warn("Amazon S3 not configured; using legacy Cloudflare R2 compatibility fallback for bucket '{}'", this.bucket);
                } else if (localFallbackEnabled && localReady) {
                    this.mode = StorageMode.LOCAL;
                    this.s3Client = null;
                    this.ownsS3Client = false;
                    this.bucket = "";
                    this.publicBaseUrl = "";
                    log.info("Object storage not configured; using local disk image storage fallback at '{}'", this.localRoot);
                } else {
                    this.mode = StorageMode.NONE;
                    this.s3Client = null;
                    this.ownsS3Client = false;
                    this.bucket = "";
                    this.publicBaseUrl = "";
                }
            }
        }
    }

    @PreDestroy
    void closeClient() {
        if (ownsS3Client && s3Client != null) {
            s3Client.close();
        }
    }

    StorageMode activeMode() {
        return mode;
    }

    String resolvedPublicBaseUrl() {
        return mode == StorageMode.LOCAL ? localPublicBaseUrl : publicBaseUrl;
    }

    @Override
    public boolean isConfigured() {
        return mode != StorageMode.NONE;
    }

    @Override
    public String putPublicObject(String objectKey, byte[] content, String contentType) {
        if ((mode == StorageMode.S3 || mode == StorageMode.R2) && s3Client != null) {
            String normalizedKey = normalizeObjectKey(objectKey);
            try {
                PutObjectRequest request = PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(normalizedKey)
                        .contentType(contentType)
                        .cacheControl("public, max-age=31536000, immutable")
                        .build();
                s3Client.putObject(request, RequestBody.fromBytes(content));
                return publicBaseUrl + "/" + normalizedKey;
            } catch (Exception ex) {
                log.error("Failed to upload image object '{}' to {} bucket '{}': {}",
                        normalizedKey, mode, bucket, ex.getMessage());
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Não foi possível armazenar a imagem no momento. Tente novamente em instantes."
                );
            }
        }
        if (mode == StorageMode.LOCAL) {
            Path target = resolveSafeLocalPath(objectKey);
            try {
                Files.createDirectories(target.getParent());
                Files.write(target, content);
                return localPublicBaseUrl + "/" + normalizeObjectKey(objectKey);
            } catch (IOException ex) {
                log.error("Failed to store local image '{}': {}", objectKey, ex.getMessage());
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
        if ((mode == StorageMode.S3 || mode == StorageMode.R2) && s3Client != null) {
            String normalizedKey = normalizeObjectKey(objectKey);
            try {
                DeleteObjectRequest request = DeleteObjectRequest.builder()
                        .bucket(bucket)
                        .key(normalizedKey)
                        .build();
                s3Client.deleteObject(request);
                return;
            } catch (Exception ex) {
                log.error("Failed to delete image object '{}' from {} bucket '{}': {}",
                        normalizedKey, mode, bucket, ex.getMessage());
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Não foi possível remover a imagem do armazenamento no momento."
                );
            }
        }
        if (mode == StorageMode.LOCAL) {
            Path target = resolveSafeLocalPath(objectKey);
            try {
                Files.deleteIfExists(target);
                return;
            } catch (IOException ex) {
                log.warn("Failed to delete local image '{}': {}", objectKey, ex.getMessage());
                return;
            }
        }
        requireConfigured();
    }

    @Override
    public Optional<byte[]> readLocalObject(String publicUrl) {
        if (mode != StorageMode.LOCAL || isBlank(publicUrl)) {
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
        if (mode != StorageMode.LOCAL || isBlank(objectKey)) {
            return Optional.empty();
        }
        try {
            Path target = resolveSafeLocalPath(objectKey);
            if (!Files.isRegularFile(target)) {
                return Optional.empty();
            }
            return Optional.of(Files.readAllBytes(target));
        } catch (Exception ex) {
            log.warn("Failed to read local image '{}': {}", objectKey, ex.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<byte[]> readManagedObject(String publicUrl) {
        if (isBlank(publicUrl)) {
            return Optional.empty();
        }
        if (mode == StorageMode.LOCAL) {
            return readLocalObject(publicUrl);
        }
        if ((mode == StorageMode.S3 || mode == StorageMode.R2) && s3Client != null && !isBlank(publicBaseUrl)) {
            String prefix = publicBaseUrl + "/";
            String trimmed = publicUrl.trim();
            if (!trimmed.startsWith(prefix)) {
                return Optional.empty();
            }
            String key = trimmed.substring(prefix.length());
            return readManagedObjectByKey(key);
        }
        return Optional.empty();
    }

    @Override
    public Optional<byte[]> readManagedObjectByKey(String objectKey) {
        if (isBlank(objectKey)) {
            return Optional.empty();
        }
        if (mode == StorageMode.LOCAL) {
            return readLocalObjectByKey(objectKey);
        }
        if ((mode == StorageMode.S3 || mode == StorageMode.R2) && s3Client != null) {
            String normalizedKey = normalizeObjectKey(objectKey);
            if (normalizedKey.isEmpty() || normalizedKey.contains("..")) {
                return Optional.empty();
            }
            try {
                GetObjectRequest request = GetObjectRequest.builder()
                        .bucket(bucket)
                        .key(normalizedKey)
                        .build();
                return Optional.of(s3Client.getObjectAsBytes(request).asByteArray());
            } catch (NoSuchKeyException ex) {
                return Optional.empty();
            } catch (S3Exception ex) {
                if (ex.statusCode() == 404) {
                    return Optional.empty();
                }
                log.warn("Failed to read {} image '{}' from bucket '{}': {}", mode, normalizedKey, bucket, ex.getMessage());
                return Optional.empty();
            } catch (Exception ex) {
                log.warn("Failed to read {} image '{}' from bucket '{}': {}", mode, normalizedKey, bucket, ex.getMessage());
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private static S3Client buildAmazonS3Client(
            String region,
            String accessKeyId,
            String secretAccessKey,
            String endpoint) {
        AwsCredentialsProvider credentialsProvider = (!isBlank(accessKeyId) && !isBlank(secretAccessKey))
                ? StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKeyId.trim(), secretAccessKey.trim()))
                : DefaultCredentialsProvider.create();

        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(region))
                .credentialsProvider(credentialsProvider);

        if (!isBlank(endpoint)) {
            builder.endpointOverride(URI.create(endpoint))
                    .serviceConfiguration(S3Configuration.builder()
                            .pathStyleAccessEnabled(true)
                            .build());
        }

        return builder.build();
    }

    private static S3Client buildLegacyR2Client(
            String endpoint,
            String region,
            String accessKeyId,
            String secretAccessKey) {
        return S3Client.builder()
                .endpointOverride(URI.create(endpoint.trim()))
                .region(Region.of(isBlank(region) ? "auto" : region.trim()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKeyId.trim(), secretAccessKey.trim())))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(true)
                        .chunkedEncodingEnabled(false)
                        .build())
                .build();
    }

    private static String resolveS3PublicUrl(String bucket, String region, String configuredPublicUrl, String endpoint) {
        String trimmed = trimTrailingSlash(configuredPublicUrl);
        if (!isBlank(trimmed)) {
            return trimmed;
        }
        if (!isBlank(bucket) && !isBlank(region) && isBlank(endpoint)) {
            return "https://" + bucket + ".s3." + region + ".amazonaws.com";
        }
        return "";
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
        log.error("Image object storage configuration is incomplete.");
        throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Armazenamento de imagens não configurado neste ambiente."
        );
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = safeTrim(value);
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
