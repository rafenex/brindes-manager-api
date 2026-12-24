package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.StoredImage;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CatalogVariantRepository;
import br.com.rafael.brindesmanager.repository.StoredImageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Serves registered catalog variant photos and company-owned stored images through the backend
 * so the browser Canvas editor can compose and export images without cross-origin tainting.
 */
@Service
public class ImageContentService {

    private static final Logger log = LoggerFactory.getLogger(ImageContentService.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    public record ImagePayload(byte[] bytes, MediaType contentType) {}

    private final CatalogVariantRepository catalogVariantRepository;
    private final StoredImageRepository storedImageRepository;
    private final ObjectStorageClient objectStorageClient;
    private final HttpClient httpClient;
    private final boolean enforcePublicNetwork;

    @Autowired
    public ImageContentService(
            CatalogVariantRepository catalogVariantRepository,
            StoredImageRepository storedImageRepository,
            ObjectStorageClient objectStorageClient) {
        this(
                catalogVariantRepository,
                storedImageRepository,
                objectStorageClient,
                HttpClient.newBuilder()
                        .connectTimeout(TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build(),
                true
        );
    }

    ImageContentService(
            CatalogVariantRepository catalogVariantRepository,
            StoredImageRepository storedImageRepository,
            HttpClient httpClient,
            boolean enforcePublicNetwork) {
        this(catalogVariantRepository, storedImageRepository, null, httpClient, enforcePublicNetwork);
    }

    ImageContentService(
            CatalogVariantRepository catalogVariantRepository,
            StoredImageRepository storedImageRepository,
            ObjectStorageClient objectStorageClient,
            HttpClient httpClient,
            boolean enforcePublicNetwork) {
        this.catalogVariantRepository = catalogVariantRepository;
        this.storedImageRepository = storedImageRepository;
        this.objectStorageClient = objectStorageClient;
        this.httpClient = httpClient;
        this.enforcePublicNetwork = enforcePublicNetwork;
    }

    @Transactional(readOnly = true)
    public ImagePayload fetchVariantPhoto(long companyId, long variantId) {
        String imageUrl = catalogVariantRepository.resolvePrimaryImageUrl(companyId, variantId)
                .map(String::trim)
                .filter(url -> !url.isBlank())
                .orElseThrow(() -> new NotFoundException("Foto da variação não encontrada."));

        return fetchRegisteredImageUrl(imageUrl);
    }

    @Transactional(readOnly = true)
    public ImagePayload fetchManagedCompanyImage(long companyId, String publicUrl) {
        if (publicUrl == null || publicUrl.isBlank()) {
            throw new BusinessException("A URL da imagem é obrigatória.");
        }
        StoredImage stored = storedImageRepository
                .findFirstByCompanyIdAndPublicUrlAndDeletedAtIsNull(companyId, publicUrl.trim())
                .or(() -> storedImageRepository
                        .findFirstByPublicUrlAndSharedTrueAndDeletedAtIsNull(publicUrl.trim())
                        .filter(img -> img.getObjectKey() == null || !img.getObjectKey().matches("^companies/\\d+/private/.*")))
                .orElseThrow(() -> new NotFoundException("Imagem não encontrada para esta empresa."));

        if (objectStorageClient != null) {
            var managedBytes = objectStorageClient.readManagedObject(stored.getPublicUrl());
            if (managedBytes.isPresent()) {
                byte[] body = managedBytes.get();
                MediaType contentType = resolveMediaType(stored.getContentType(), body);
                return new ImagePayload(body, contentType);
            }
        }

        return downloadValidatedImage(stored.getPublicUrl());
    }

    @Transactional(readOnly = true)
    public ImagePayload fetchRegisteredImageUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new NotFoundException("Foto da variação não encontrada.");
        }
        if (objectStorageClient != null) {
            var managedBytes = objectStorageClient.readManagedObject(rawUrl.trim());
            if (managedBytes.isPresent()) {
                byte[] body = managedBytes.get();
                return new ImagePayload(body, resolveMediaType(null, body));
            }
        }
        return downloadValidatedImage(rawUrl.trim());
    }

    ImagePayload downloadValidatedImage(String rawUrl) {
        URI uri = parseAndValidateOrigin(rawUrl);
        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(TIMEOUT)
                    .header("Accept", "image/*")
                    .GET()
                    .build();
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Image fetch from '{}' failed with status {}", uri.getHost(), response.statusCode());
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Não foi possível carregar a imagem na origem cadastrada."
                );
            }
            byte[] body = response.body();
            if (body == null || body.length == 0) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "A imagem retornada pela origem está vazia."
                );
            }
            if (body.length > ImageProcessor.MAX_UPLOAD_BYTES) {
                throw new ResponseStatusException(
                        HttpStatus.PAYLOAD_TOO_LARGE,
                        "A imagem excede o limite máximo permitido."
                );
            }
            MediaType contentType = resolveMediaType(
                    response.headers().firstValue("Content-Type").orElse(null),
                    body
            );
            return new ImagePayload(body, contentType);
        } catch (ResponseStatusException | BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Error fetching image from '{}': {}", uri.getHost(), ex.getMessage());
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Não foi possível carregar a imagem na origem cadastrada."
            );
        }
    }

    URI parseAndValidateOrigin(String rawUrl) {
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("URL de imagem inválida.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new BusinessException("Origem de imagem não permitida.");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BusinessException("Origem de imagem inválida.");
        }
        if (enforcePublicNetwork) {
            validatePublicHost(host);
        }
        return uri;
    }

    private void validatePublicHost(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new BusinessException("Origem de imagem inválida.");
            }
            for (InetAddress address : addresses) {
                if (address.isAnyLocalAddress()
                        || address.isLoopbackAddress()
                        || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress()
                        || address.isMulticastAddress()) {
                    throw new BusinessException("Origem de imagem não permitida.");
                }
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException("Não foi possível validar a origem da imagem.");
        }
    }

    private MediaType resolveMediaType(String headerValue, byte[] bytes) {
        if (headerValue != null && !headerValue.isBlank()) {
            try {
                MediaType parsed = MediaType.parseMediaType(headerValue.split(";")[0].trim());
                if ("image".equalsIgnoreCase(parsed.getType())) {
                    return parsed;
                }
            } catch (Exception ignored) {
                // Fallback to magic-byte sniffing below
            }
        }
        if (bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return MediaType.IMAGE_PNG;
        }
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return MediaType.IMAGE_JPEG;
        }
        if (bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return MediaType.parseMediaType("image/webp");
        }
        throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "A origem cadastrada não retornou uma imagem válida."
        );
    }
}
