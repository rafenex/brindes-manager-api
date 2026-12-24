package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.response.StorageUsageResponse;
import br.com.rafael.brindesmanager.dto.response.StoredImageResponse;
import br.com.rafael.brindesmanager.entity.StoredImage;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.StoredImageRepository;
import br.com.rafael.brindesmanager.service.ImageProcessor.ProcessedImage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Serviço centralizado e reutilizável de armazenamento de imagens (Amazon S3 em ambiente publicado,
 * disco local no desenvolvimento e compatibilidade transitória com Cloudflare R2).
 * Projetado para reuso por produtos, variações, logo de empresa, personalização e futuros módulos.
 */
@Service
public class ImageStorageService {

    private static final Logger log = LoggerFactory.getLogger(ImageStorageService.class);
    public static final long DEFAULT_GLOBAL_LIMIT_BYTES = 5L * 1024L * 1024L * 1024L; // 5 GB

    private final StoredImageRepository storedImageRepository;
    private final ObjectStorageClient objectStorageClient;
    private final ImageProcessor imageProcessor;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactionManager;
    private final long globalLimitBytes;

    public ImageStorageService(
            StoredImageRepository storedImageRepository,
            ObjectStorageClient objectStorageClient,
            ImageProcessor imageProcessor,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            @Value("${app.storage.global-limit-bytes:${app.r2.global-limit-bytes:5368709120}}") long globalLimitBytes) {
        this.storedImageRepository = storedImageRepository;
        this.objectStorageClient = objectStorageClient;
        this.imageProcessor = imageProcessor;
        this.jdbc = jdbc;
        this.transactionManager = transactionManager;
        this.globalLimitBytes = globalLimitBytes > 0 ? globalLimitBytes : DEFAULT_GLOBAL_LIMIT_BYTES;
    }

    @Transactional
    public StoredImageResponse upload(long companyId, MultipartFile file) {
        return upload(companyId, file, false);
    }

    @Transactional
    public StoredImageResponse uploadPrivate(long companyId, MultipartFile file) {
        return upload(companyId, file, true);
    }

    private StoredImageResponse upload(long companyId, MultipartFile file, boolean privateArtwork) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("O arquivo de imagem é obrigatório.");
        }
        if (file.getSize() > ImageProcessor.MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "A imagem excede o limite máximo de 10 MB."
            );
        }
        try {
            return uploadBytes(companyId, file.getBytes(), file.getOriginalFilename(), privateArtwork);
        } catch (IOException ex) {
            throw new BusinessException("Não foi possível ler o arquivo enviado.");
        }
    }

    @Transactional
    public StoredImageResponse uploadBytes(long companyId, byte[] rawBytes, String originalFilename) {
        return uploadBytes(companyId, rawBytes, originalFilename, false);
    }

    @Transactional
    public StoredImageResponse uploadPrivateBytes(long companyId, byte[] rawBytes, String originalFilename) {
        return uploadBytes(companyId, rawBytes, originalFilename, true);
    }

    private StoredImageResponse uploadBytes(long companyId, byte[] rawBytes, String originalFilename, boolean privateArtwork) {
        ProcessedImage processed = imageProcessor.validateAndOptimize(rawBytes);

        // Serializa a verificação do limite global de 5 GB entre uploads concorrentes
        jdbc.query("select pg_advisory_xact_lock(?)", rs -> {}, 37001);
        long currentGlobalBytes = storedImageRepository.sumActiveBytesGlobal();
        if (currentGlobalBytes + processed.bytes().length > globalLimitBytes) {
            throw new ResponseStatusException(
                    HttpStatus.INSUFFICIENT_STORAGE,
                    "Limite preventivo global de armazenamento (5 GB) atingido. Remova imagens não utilizadas antes de enviar novas."
            );
        }

        String objectKey = buildUniqueObjectKey(companyId, processed.extension(), privateArtwork);
        String publicUrl = objectStorageClient.putPublicObject(objectKey, processed.bytes(), processed.contentType());

        try {
            StoredImage saved = storedImageRepository.save(StoredImage.builder()
                    .companyId(companyId)
                    .objectKey(objectKey)
                    .publicUrl(publicUrl)
                    .contentType(processed.contentType())
                    .originalFilename(sanitizeFilename(originalFilename))
                    .sizeBytes((long) processed.bytes().length)
                    .width(processed.width())
                    .height(processed.height())
                    .build());

            return toResponse(saved);
        } catch (RuntimeException ex) {
            // Rollback compensatório no armazenamento de objetos se falhar ao salvar metadados no banco
            try {
                objectStorageClient.deleteObject(objectKey);
            } catch (Exception cleanupEx) {
                log.warn("Failed to rollback stored object '{}' after DB failure: {}", objectKey, cleanupEx.getMessage());
            }
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public StorageUsageResponse getUsage(long companyId) {
        long globalUsed = storedImageRepository.sumActiveBytesGlobal();
        long companyUsed = storedImageRepository.sumActiveBytesByCompany(companyId);
        long companyCount = storedImageRepository.countByCompanyIdAndDeletedAtIsNull(companyId);
        return new StorageUsageResponse(globalUsed, globalLimitBytes, companyUsed, companyCount);
    }

    @Transactional
    public void markUrlsAsShared(Collection<String> urls) {
        if (urls == null || urls.isEmpty()) {
            return;
        }
        List<String> clean = urls.stream()
                .filter(u -> u != null && !u.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (clean.isEmpty()) {
            return;
        }
        jdbc.update(connection -> {
            var ps = connection.prepareStatement("""
                    update stored_images
                    set shared = true
                    where public_url = any (?)
                      and deleted_at is null
                      and object_key not like 'companies/%/private/%'
                    """);
            ps.setArray(1, connection.createArrayOf("text", clean.toArray(String[]::new)));
            return ps;
        });
    }

    @Transactional
    public void deleteById(long companyId, long imageId) {
        deleteById(companyId, imageId, false);
    }

    @Transactional
    public void deleteById(long companyId, long imageId, boolean isSuperAdmin) {
        StoredImage image;
        if (isSuperAdmin) {
            image = storedImageRepository.findByIdAndDeletedAtIsNull(imageId)
                    .orElseThrow(() -> new NotFoundException("Imagem não encontrada."));
        } else {
            image = storedImageRepository.findByIdAndCompanyIdAndDeletedAtIsNull(imageId, companyId)
                    .orElseGet(() -> {
                        var any = storedImageRepository.findByIdAndDeletedAtIsNull(imageId);
                        if (any.isPresent() && Boolean.TRUE.equals(any.get().getShared())) {
                            throw new AccessDeniedException("Apenas SUPER_ADMIN pode excluir imagens centrais compartilhadas.");
                        }
                        throw new NotFoundException("Imagem não encontrada.");
                    });
            if (Boolean.TRUE.equals(image.getShared())) {
                throw new AccessDeniedException("Apenas SUPER_ADMIN pode excluir imagens centrais compartilhadas.");
            }
        }

        if (isUrlReferencedAnywhere(image.getPublicUrl())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Esta imagem ainda está vinculada a um registro ativo e não pode ser excluída."
            );
        }

        objectStorageClient.deleteObject(image.getObjectKey());
        image.setDeletedAt(OffsetDateTime.now());
        storedImageRepository.save(image);
    }

    public void scheduleGlobalCleanupAfterCommit(Collection<String> candidateUrls) {
        if (candidateUrls == null || candidateUrls.isEmpty()) {
            return;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String url : candidateUrls) {
            if (url != null && !url.isBlank()) {
                normalized.add(url.trim());
            }
        }
        if (normalized.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cleanupUnusedGlobalUrls(normalized);
                }
            });
        } else {
            cleanupUnusedGlobalUrls(normalized);
        }
    }

    private void cleanupUnusedGlobalUrls(Collection<String> candidateUrls) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> {
            List<StoredImage> managedImages = storedImageRepository
                    .findAllByPublicUrlInAndDeletedAtIsNull(candidateUrls);
            for (StoredImage image : managedImages) {
                if (isUrlReferencedAnywhere(image.getPublicUrl())) {
                    continue;
                }
                try {
                    objectStorageClient.deleteObject(image.getObjectKey());
                    image.setDeletedAt(OffsetDateTime.now());
                    storedImageRepository.save(image);
                } catch (Exception ex) {
                    log.warn("Could not delete unreferenced global stored object '{}' after commit: {}",
                            image.getObjectKey(), ex.getMessage());
                }
            }
        });
    }

    /**
     * Agenda a verificação e limpeza segura de URLs removidas SOMENTE APÓS o commit da transação atual no banco.
     * Nunca exclui URLs externas (como XBZ) e nunca exclui arquivos ainda referenciados em produtos,
     * variações, empresas ou banners do site.
     */
    public void scheduleCleanupAfterCommit(long companyId, Collection<String> candidateUrls) {
        if (candidateUrls == null || candidateUrls.isEmpty()) {
            return;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String url : candidateUrls) {
            if (url != null && !url.isBlank()) {
                normalized.add(url.trim());
            }
        }
        if (normalized.isEmpty()) {
            return;
        }

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cleanupUnusedManagedUrls(companyId, normalized);
                }
            });
        } else {
            cleanupUnusedManagedUrls(companyId, normalized);
        }
    }

    void cleanupUnusedManagedUrls(long companyId, Collection<String> candidateUrls) {
        if (candidateUrls == null || candidateUrls.isEmpty()) {
            return;
        }
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> {
            // Apenas imagens gerenciadas desta empresa em stored_images (nunca URLs externas como XBZ)
            List<StoredImage> managedImages = storedImageRepository
                    .findAllByCompanyIdAndPublicUrlInAndDeletedAtIsNull(companyId, candidateUrls);

            for (StoredImage image : managedImages) {
                if (isUrlReferencedAnywhere(image.getPublicUrl())) {
                    continue;
                }
                try {
                    objectStorageClient.deleteObject(image.getObjectKey());
                    image.setDeletedAt(OffsetDateTime.now());
                    storedImageRepository.save(image);
                } catch (Exception ex) {
                    log.warn("Could not delete unreferenced stored object '{}' after commit: {}",
                            image.getObjectKey(), ex.getMessage());
                }
            }
        });
    }

    public boolean isUrlReferencedAnywhere(String publicUrl) {
        if (publicUrl == null || publicUrl.isBlank()) {
            return false;
        }
        Boolean referenced = jdbc.queryForObject("""
                select (
                    exists(
                        select 1 from catalog_products p
                        where p.active
                          and p.image_urls is not null
                          and exists (select 1 from jsonb_array_elements_text(p.image_urls) u where u = ?)
                    )
                    or exists(
                        select 1 from catalog_variants v
                        join catalog_products p on p.id = v.product_id
                        where p.active
                          and v.active
                          and v.image_urls is not null
                          and exists (select 1 from jsonb_array_elements_text(v.image_urls) u where u = ?)
                    )
                    or exists(
                        select 1 from catalog_company_products cp
                        join catalog_products p on p.id = cp.product_id
                        where p.active
                          and cp.active
                          and cp.image_urls is not null
                          and exists (select 1 from jsonb_array_elements_text(cp.image_urls) u where u = ?)
                    )
                    or exists(
                        select 1 from catalog_company_variants cv
                        join catalog_variants v on v.id = cv.variant_id
                        join catalog_products p on p.id = v.product_id
                        join catalog_company_products cp on cp.company_id = cv.company_id and cp.product_id = p.id
                        where p.active
                          and cp.active
                          and v.active
                          and not cv.hidden
                          and cv.image_urls is not null
                          and exists (select 1 from jsonb_array_elements_text(cv.image_urls) u where u = ?)
                    )
                    or exists(
                        select 1 from catalog_variants v
                        join catalog_products p on p.id = v.product_id
                        where p.active
                          and v.active
                          and v.image_url = ?
                    )
                    or exists(
                        select 1 from companies c
                        where c.active
                          and c.logo_url = ?
                    )
                    or exists(
                        select 1 from product_instagram_posts pip
                        where pip.image_url = ?
                    )
                    or exists(
                        select 1 from order_items oi
                        join customer_orders co on co.id = oi.order_id
                        where co.active
                          and (
                              oi.composed_image_url = ?
                              or oi.logo_image_url = ?
                              or (
                                  oi.customization_elements is not null
                                  and oi.customization_elements <> ''
                                  and exists (
                                      select 1 from jsonb_array_elements(oi.customization_elements::jsonb) el
                                      where el->>'imageUrl' = ?
                                  )
                              )
                          )
                    )
                    or exists(
                        select 1 from store_quotes sq
                        where sq.draft is not null
                          and exists (
                              select 1 from jsonb_array_elements(coalesce(sq.draft->'items', '[]'::jsonb)) item
                              where item->>'composedImageUrl' = ?
                                 or item->>'logoImageUrl' = ?
                                 or exists (
                                     select 1 from jsonb_array_elements(coalesce(item->'customizationElements', '[]'::jsonb)) el
                                     where el->>'imageUrl' = ?
                                 )
                          )
                    )
                    or exists(
                        select 1 from company_site_banners b
                        where b.image_url = ?
                    )
                )
                """, Boolean.class, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl, publicUrl);
        return Boolean.TRUE.equals(referenced);
    }

    /**
     * Indica se a chave pertence a uma arte privada (logo ou prévia de orçamento/pedido),
     * que NÃO pode ser entregue pela rota pública {@code /api/public/storage/**}.
     */
    @Transactional(readOnly = true)
    public boolean isPrivateObjectKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return false;
        }
        String normalized = rawKey.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.matches("^companies/\\d+/private/.*")) {
            return true;
        }
        Boolean privateByReference = jdbc.queryForObject("""
                select exists(
                    select 1 from stored_images si
                    where si.object_key = ?
                      and si.deleted_at is null
                      and (
                          exists(
                              select 1 from order_items oi
                              join customer_orders co on co.id = oi.order_id
                              where co.active
                                and (
                                    oi.composed_image_url = si.public_url
                                    or oi.logo_image_url = si.public_url
                                    or (
                                        oi.customization_elements is not null
                                        and oi.customization_elements <> ''
                                        and exists (
                                            select 1 from jsonb_array_elements(oi.customization_elements::jsonb) el
                                            where el->>'imageUrl' = si.public_url
                                        )
                                    )
                                )
                          )
                          or exists(
                              select 1 from store_quotes sq
                              where sq.draft is not null
                                and exists (
                                    select 1 from jsonb_array_elements(coalesce(sq.draft->'items', '[]'::jsonb)) item
                                    where item->>'composedImageUrl' = si.public_url
                                       or item->>'logoImageUrl' = si.public_url
                                       or exists (
                                           select 1 from jsonb_array_elements(coalesce(item->'customizationElements', '[]'::jsonb)) el
                                           where el->>'imageUrl' = si.public_url
                                       )
                                )
                          )
                      )
                      and not exists(
                          select 1 from catalog_company_products cp
                          join catalog_products p on p.id = cp.product_id
                          where p.active
                            and cp.image_urls is not null
                            and exists (select 1 from jsonb_array_elements_text(cp.image_urls) u where u = si.public_url)
                      )
                      and not exists(
                          select 1 from catalog_company_variants cv
                          join catalog_variants v on v.id = cv.variant_id
                          join catalog_products p on p.id = v.product_id
                          where p.active
                            and v.active
                            and not cv.hidden
                            and cv.image_urls is not null
                            and exists (select 1 from jsonb_array_elements_text(cv.image_urls) u where u = si.public_url)
                      )
                      and not exists(
                          select 1 from catalog_variants v
                          join catalog_products p on p.id = v.product_id
                          where p.active
                            and v.active
                            and v.image_url = si.public_url
                      )
                      and not exists(
                          select 1 from companies c
                          where c.active
                            and c.logo_url = si.public_url
                      )
                      and not exists(
                          select 1 from company_site_banners b
                          where b.image_url = si.public_url
                      )
                )
                """, Boolean.class, normalized);
        return Boolean.TRUE.equals(privateByReference);
    }

    private String buildUniqueObjectKey(long companyId, String extension, boolean privateArtwork) {
        LocalDate today = LocalDate.now();
        if (privateArtwork) {
            return String.format("companies/%d/private/%04d/%02d/%s.%s",
                    companyId, today.getYear(), today.getMonthValue(), UUID.randomUUID(), extension);
        }
        return String.format("companies/%d/%04d/%02d/%s.%s",
                companyId, today.getYear(), today.getMonthValue(), UUID.randomUUID(), extension);
    }

    private String sanitizeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return null;
        }
        String cleaned = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.length() > 255 ? cleaned.substring(0, 255) : cleaned;
    }

    private StoredImageResponse toResponse(StoredImage image) {
        return new StoredImageResponse(
                image.getId(),
                image.getPublicUrl(),
                image.getContentType(),
                image.getSizeBytes(),
                image.getWidth(),
                image.getHeight(),
                image.getCreatedAt()
        );
    }
}
