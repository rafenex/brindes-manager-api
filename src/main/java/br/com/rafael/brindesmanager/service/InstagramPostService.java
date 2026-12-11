package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.GenerateInstagramPostRequest;
import br.com.rafael.brindesmanager.dto.request.SaveInstagramPostRequest;
import br.com.rafael.brindesmanager.dto.response.*;
import br.com.rafael.brindesmanager.dto.response.InstagramPostContextResponse.CatalogPhoto;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.InstagramPostScenario;
import br.com.rafael.brindesmanager.entity.ProductInstagramPost;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.InstagramPostProviderException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.ProductInstagramPostRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class InstagramPostService {

    private static final Logger log = LoggerFactory.getLogger(InstagramPostService.class);
    public static final String CAPTION_FALLBACK_WARNING = "Não conseguimos gerar a legenda. Você pode escrevê-la aqui.";

    private final CurrentUserService currentUserService;
    private final ProductEditorService productEditorService;
    private final InstagramPostScenarioService scenarioService;
    private final InstagramPostQuotaService quotaService;
    private final InstagramImageGeneratorClient imageGeneratorClient;
    private final InstagramCaptionGeneratorClient captionGeneratorClient;
    private final ImageStorageService imageStorageService;
    private final ProductInstagramPostRepository postRepository;
    private final AppUserRepository appUserRepository;

    @Transactional(readOnly = true)
    public InstagramPostContextResponse getContext(long productId) {
        AppUser user = currentUserService.getCurrentUser();
        long companyId = user.getCompany().getId();
        ProductEditorService.Product product = productEditorService.read(productId);

        List<CatalogPhoto> photos = collectCatalogPhotos(product);
        List<InstagramPostScenarioResponse> scenarios = scenarioService.listAvailable(companyId);
        InstagramPostQuotaResponse quota = quotaService.getQuota(companyId);

        return new InstagramPostContextResponse(
                product.id(),
                product.name(),
                product.reference(),
                user.getCompany().getName(),
                photos,
                scenarios,
                quota
        );
    }

    public InstagramPostGenerateResponse generate(long productId, GenerateInstagramPostRequest request) {
        AppUser user = currentUserService.getCurrentUser();
        long companyId = user.getCompany().getId();
        long userId = user.getId();
        String companyName = user.getCompany().getName();

        ProductEditorService.Product product = productEditorService.read(productId);
        CatalogPhoto selectedPhoto = requireCatalogPhoto(product, request.referenceImageUrl());
        InstagramPostScenario scenario = request.scenarioId() != null
                ? scenarioService.requireAvailableForCompany(request.scenarioId(), companyId)
                : null;
        String postDescription = request.effectiveDescription();
        if (scenario == null && postDescription == null) {
            throw new BusinessException("Descreva o post antes de gerar.");
        }

        String scenarioName = scenario != null ? scenario.getName() : "Post personalizado";
        String scenarioDescription = scenario != null ? scenario.getDescription() : null;
        boolean isDefaultScenario = scenario != null && scenario.isDefaultScenario();

        Long usageId = quotaService.reserveGenerationSlot(companyId, productId, userId);
        InstagramImageGeneratorClient.GeneratedImage generatedImage;
        try {
            generatedImage = imageGeneratorClient.generate(new InstagramImageGeneratorClient.ImageGenerationRequest(
                    product.name(),
                    product.reference(),
                    product.description(),
                    selectedPhoto.label(),
                    selectedPhoto.url(),
                    scenarioName,
                    scenarioDescription,
                    isDefaultScenario,
                    postDescription
            ));
            quotaService.markSucceeded(
                    usageId,
                    generatedImage.provider(),
                    generatedImage.model(),
                    generatedImage.tokenUsage()
            );
        } catch (InstagramPostProviderException ex) {
            quotaService.markFailed(usageId, ex.getErrorCode());
            throw ex;
        } catch (RuntimeException ex) {
            quotaService.markFailed(usageId, "IMAGE_GENERATION_ERROR");
            log.warn("Unexpected error generating Instagram image for product {}: {}", productId, ex.getMessage());
            throw InstagramPostProviderException.unavailable(
                    "IMAGE_GENERATION_ERROR",
                    "Não foi possível gerar a imagem no momento. Tente novamente em instantes."
            );
        }

        String caption = "";
        boolean captionGenerated = false;
        String captionWarning = null;
        try {
            String generatedCaption = captionGeneratorClient.generateCaption(
                    new InstagramCaptionGeneratorClient.CaptionGenerationRequest(
                            companyName,
                            product.name(),
                            product.reference(),
                            product.description(),
                            selectedPhoto.label(),
                            scenarioName,
                            scenarioDescription,
                            isDefaultScenario,
                            postDescription,
                            false
                    )
            );
            if (generatedCaption != null && !generatedCaption.isBlank()) {
                caption = generatedCaption.trim();
                captionGenerated = true;
            } else {
                captionWarning = CAPTION_FALLBACK_WARNING;
            }
        } catch (RuntimeException ex) {
            log.warn("Caption generation failed for product {} (image succeeded): {}", productId, ex.getMessage());
            captionWarning = CAPTION_FALLBACK_WARNING;
        }

        InstagramPostQuotaResponse updatedQuota = quotaService.getQuota(companyId);
        return new InstagramPostGenerateResponse(
                Base64.getEncoder().encodeToString(generatedImage.bytes()),
                generatedImage.contentType(),
                generatedImage.width(),
                generatedImage.height(),
                caption,
                captionGenerated,
                captionWarning,
                scenario != null ? scenario.getId() : null,
                scenarioName,
                selectedPhoto.url(),
                updatedQuota
        );
    }

    public InstagramPostRegenerateImageResponse regenerateImage(long productId, GenerateInstagramPostRequest request) {
        AppUser user = currentUserService.getCurrentUser();
        long companyId = user.getCompany().getId();
        long userId = user.getId();

        ProductEditorService.Product product = productEditorService.read(productId);
        CatalogPhoto selectedPhoto = requireCatalogPhoto(product, request.referenceImageUrl());
        InstagramPostScenario scenario = request.scenarioId() != null
                ? scenarioService.requireAvailableForCompany(request.scenarioId(), companyId)
                : null;
        String postDescription = request.effectiveDescription();
        if (scenario == null && postDescription == null) {
            throw new BusinessException("Descreva o post antes de gerar outra imagem.");
        }

        String scenarioName = scenario != null ? scenario.getName() : "Post personalizado";
        String scenarioDescription = scenario != null ? scenario.getDescription() : null;
        boolean isDefaultScenario = scenario != null && scenario.isDefaultScenario();

        Long usageId = quotaService.reserveGenerationSlot(companyId, productId, userId);
        InstagramImageGeneratorClient.GeneratedImage generatedImage;
        try {
            generatedImage = imageGeneratorClient.generate(new InstagramImageGeneratorClient.ImageGenerationRequest(
                    product.name(),
                    product.reference(),
                    product.description(),
                    selectedPhoto.label(),
                    selectedPhoto.url(),
                    scenarioName,
                    scenarioDescription,
                    isDefaultScenario,
                    postDescription
            ));
            quotaService.markSucceeded(
                    usageId,
                    generatedImage.provider(),
                    generatedImage.model(),
                    generatedImage.tokenUsage()
            );
        } catch (InstagramPostProviderException ex) {
            quotaService.markFailed(usageId, ex.getErrorCode());
            throw ex;
        } catch (RuntimeException ex) {
            quotaService.markFailed(usageId, "IMAGE_GENERATION_ERROR");
            log.warn("Unexpected error regenerating Instagram image for product {}: {}", productId, ex.getMessage());
            throw InstagramPostProviderException.unavailable(
                    "IMAGE_GENERATION_ERROR",
                    "Não foi possível gerar outra imagem no momento. Tente novamente em instantes."
            );
        }

        return new InstagramPostRegenerateImageResponse(
                Base64.getEncoder().encodeToString(generatedImage.bytes()),
                generatedImage.contentType(),
                generatedImage.width(),
                generatedImage.height(),
                quotaService.getQuota(companyId)
        );
    }

    @Transactional(readOnly = true)
    public List<ProductInstagramPostResponse> listSavedPosts(long productId) {
        long companyId = currentUserService.getCurrentCompanyId();
        // Valida que o produto existe e pertence/está acessível à empresa do usuário
        productEditorService.read(productId);

        List<ProductInstagramPost> posts = postRepository
                .findAllByCompanyIdAndProductIdOrderByCreatedAtDescIdDesc(companyId, productId);
        if (posts.isEmpty()) {
            return List.of();
        }

        Set<Long> userIds = posts.stream()
                .map(ProductInstagramPost::getCreatedByUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, String> userNames = appUserRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(AppUser::getId, AppUser::getName));

        return posts.stream()
                .map(post -> toPostResponse(post, userNames.get(post.getCreatedByUserId())))
                .toList();
    }

    @Transactional
    public ProductInstagramPostResponse savePost(long productId, SaveInstagramPostRequest request) {
        AppUser user = currentUserService.getCurrentUser();
        long companyId = user.getCompany().getId();
        productEditorService.read(productId);

        byte[] imageBytes = decodeImageBase64(request.imageBase64());
        String filename = buildSavedFilename(productId, request.imageContentType());
        StoredImageResponse stored = imageStorageService.uploadBytes(companyId, imageBytes, filename);

        Long validScenarioId = null;
        String scenarioSnapshot = normalizeOptional(request.scenarioName());
        if (request.scenarioId() != null) {
            try {
                InstagramPostScenario scenario = scenarioService.requireAvailableForCompany(request.scenarioId(), companyId);
                validScenarioId = scenario.getId();
                if (scenarioSnapshot == null) {
                    scenarioSnapshot = scenario.getName();
                }
            } catch (NotFoundException ignored) {
                // Cenário pode ter sido removido antes do salvamento; preserva apenas o snapshot
            }
        }
        if (scenarioSnapshot == null) {
            scenarioSnapshot = "Post personalizado";
        }

        ProductInstagramPost saved = postRepository.save(ProductInstagramPost.builder()
                .companyId(companyId)
                .productId(productId)
                .storedImageId(stored.id())
                .imageUrl(stored.url())
                .caption(request.caption() == null ? "" : request.caption().trim())
                .scenarioId(validScenarioId)
                .scenarioNameSnapshot(scenarioSnapshot)
                .referenceImageUrl(request.referenceImageUrl().trim())
                .postDetails(normalizeOptional(request.postDetails()))
                .createdByUserId(user.getId())
                .build());

        return toPostResponse(saved, user.getName());
    }

    @Transactional
    public void deleteSavedPost(long productId, long postId) {
        long companyId = currentUserService.getCurrentCompanyId();
        productEditorService.read(productId);

        ProductInstagramPost post = postRepository.findByIdAndCompanyIdAndProductId(postId, companyId, productId)
                .orElseThrow(() -> new NotFoundException("Post salvo não encontrado."));

        String imageUrl = post.getImageUrl();
        postRepository.delete(post);
        postRepository.flush();

        imageStorageService.scheduleCleanupAfterCommit(companyId, List.of(imageUrl));
    }

    List<CatalogPhoto> collectCatalogPhotos(ProductEditorService.Product product) {
        Map<String, CatalogPhoto> byUrl = new LinkedHashMap<>();

        if (product.imageUrls() != null) {
            for (String rawUrl : product.imageUrls()) {
                String url = normalizeOptional(rawUrl);
                if (url != null) {
                    byUrl.putIfAbsent(url, new CatalogPhoto(url, "Galeria principal", "PRODUCT_GALLERY"));
                }
            }
        }

        if (product.simpleVariant() != null && product.simpleVariant().imageUrls() != null) {
            for (String rawUrl : product.simpleVariant().imageUrls()) {
                String url = normalizeOptional(rawUrl);
                if (url != null) {
                    byUrl.putIfAbsent(url, new CatalogPhoto(url, "Galeria principal", "PRODUCT_GALLERY"));
                }
            }
        }

        if (product.variants() != null) {
            for (ProductEditorService.Variant variant : product.variants()) {
                if (variant == null || variant.imageUrls() == null) {
                    continue;
                }
                String variantLabel = formatVariantLabel(variant);
                for (String rawUrl : variant.imageUrls()) {
                    String url = normalizeOptional(rawUrl);
                    if (url == null) {
                        continue;
                    }
                    CatalogPhoto existing = byUrl.get(url);
                    if (existing == null) {
                        byUrl.put(url, new CatalogPhoto(url, variantLabel, "VARIANT"));
                    } else if ("PRODUCT_GALLERY".equals(existing.source())
                            && !"Variação".equals(variantLabel)) {
                        byUrl.put(url, new CatalogPhoto(url, variantLabel, "VARIANT"));
                    }
                }
            }
        }

        return List.copyOf(byUrl.values());
    }

    private CatalogPhoto requireCatalogPhoto(ProductEditorService.Product product, String referenceImageUrl) {
        List<CatalogPhoto> photos = collectCatalogPhotos(product);
        if (photos.isEmpty()) {
            throw new BusinessException("Este produto não possui fotos cadastradas no catálogo. Adicione uma foto antes de criar um post.");
        }
        String target = normalizeOptional(referenceImageUrl);
        if (target == null) {
            throw new BusinessException("Selecione uma foto do catálogo do produto.");
        }
        return photos.stream()
                .filter(photo -> photo.url().equals(target))
                .findFirst()
                .orElseThrow(() -> new BusinessException("A foto selecionada não pertence ao catálogo deste produto."));
    }

    private String formatVariantLabel(ProductEditorService.Variant variant) {
        List<String> parts = new ArrayList<>();
        String color = normalizeOptional(variant.color());
        String size = normalizeOptional(variant.size());
        String commercialName = normalizeOptional(variant.commercialName());

        if (color != null) {
            parts.add(color);
        }
        if (size != null && !size.equalsIgnoreCase(color)) {
            parts.add(size);
        }
        if (parts.isEmpty() && commercialName != null) {
            parts.add(commercialName);
        }
        if (parts.isEmpty()) {
            String ref = normalizeOptional(variant.reference());
            if (ref != null) {
                parts.add(ref);
            }
        }
        return parts.isEmpty() ? "Variação" : String.join(" · ", parts);
    }

    private byte[] decodeImageBase64(String rawBase64) {
        if (rawBase64 == null || rawBase64.isBlank()) {
            throw new BusinessException("A imagem gerada é obrigatória para salvar o post.");
        }
        String cleaned = rawBase64.trim();
        int commaIdx = cleaned.indexOf(',');
        if (cleaned.startsWith("data:") && commaIdx > 0) {
            cleaned = cleaned.substring(commaIdx + 1);
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(cleaned);
            if (decoded.length == 0) {
                throw new BusinessException("A imagem enviada para salvamento está vazia.");
            }
            return decoded;
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("A imagem enviada para salvamento está em formato inválido.");
        }
    }

    private String buildSavedFilename(long productId, String contentType) {
        String ext = (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("png")) ? "png" : "jpg";
        return "instagram-post-product-" + productId + "." + ext;
    }

    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private ProductInstagramPostResponse toPostResponse(ProductInstagramPost post, String createdByName) {
        return new ProductInstagramPostResponse(
                post.getId(),
                post.getProductId(),
                post.getImageUrl(),
                post.getCaption(),
                post.getScenarioNameSnapshot(),
                post.getReferenceImageUrl(),
                post.getPostDetails(),
                createdByName,
                post.getCreatedAt()
        );
    }
}
