package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.OrderItemCustomText;
import br.com.rafael.brindesmanager.dto.OrderItemCustomizationElement;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.repository.PublicCatalogRepository;
import br.com.rafael.brindesmanager.repository.PublicCatalogRepository.PublicBanner;
import br.com.rafael.brindesmanager.repository.PublicCatalogRepository.PublicCategory;
import br.com.rafael.brindesmanager.repository.PublicCatalogRepository.PublicProductCard;
import br.com.rafael.brindesmanager.repository.PublicCatalogRepository.PublicProductDetail;
import br.com.rafael.brindesmanager.repository.PublicCatalogRepository.PublicVariant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class PublicCatalogService {

    public record PublicCompany(String name, String logoUrl, String phone, String email,
                                String address, String primaryColor, String secondaryColor,
                                String tagline, String businessHours, String whatsapp,
                                String instagramUrl, String facebookUrl, String linkedinUrl,
                                String websiteUrl) {}

    public record HomeResponse(PublicCompany company, List<PublicBanner> banners,
                               List<PublicCategory> categories,
                               List<PublicProductCard> featuredProducts) {}

    public record ProductsResponse(PublicCompany company, List<PublicProductCard> items,
                                   int page, int size, long totalItems) {}

    public record ProductDetailResponse(PublicCompany company, PublicProductDetail product) {}

    public record LogoPayload(byte[] bytes, String contentType) {}

    private static final Pattern SIMPLE_EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    public record SubmitQuoteItemCustomization(
            Double logoPosX,
            Double logoPosY,
            Double logoScale,
            Double logoRotation,
            Boolean logoRemoveWhiteBg,
            String logoWhiteBgMode,
            List<OrderItemCustomText> customTexts,
            Integer productRotation,
            List<OrderItemCustomizationElement> customizationElements
    ) {
        public SubmitQuoteItemCustomization(
                Double logoPosX,
                Double logoPosY,
                Double logoScale,
                Double logoRotation,
                Boolean logoRemoveWhiteBg,
                String logoWhiteBgMode,
                List<OrderItemCustomText> customTexts,
                Integer productRotation
        ) {
            this(logoPosX, logoPosY, logoScale, logoRotation, logoRemoveWhiteBg, logoWhiteBgMode, customTexts, productRotation, null);
        }
    }

    public record SubmitQuoteItemRequest(
            Long productId,
            Long variantId,
            Integer quantity,
            SubmitQuoteItemCustomization customization
    ) {
        public SubmitQuoteItemRequest(Long productId, Long variantId, Integer quantity) {
            this(productId, variantId, quantity, null);
        }
    }

    public record SubmitQuoteRequest(
            String customerName,
            String customerEmail,
            String customerPhone,
            String customerCompany,
            String customerDocument,
            String notes,
            List<SubmitQuoteItemRequest> items
    ) {}

    public record SubmitQuoteResponse(
            long quoteId,
            String protocol,
            OffsetDateTime receivedAt,
            int itemsCount,
            BigDecimal estimatedTotal,
            boolean hasConsultativeItems
    ) {}

    private final CompanyRepository companyRepository;
    private final PublicCatalogRepository publicCatalogRepository;
    private final StoreQuoteService storeQuoteService;
    private final ImageStorageService imageStorageService;
    private final ImageContentService imageContentService;

    @Transactional(readOnly = true)
    public HomeResponse home(String rawDomain) {
        Company company = resolveCompany(rawDomain);
        List<PublicBanner> banners = publicCatalogRepository.banners(company.getId());
        List<PublicCategory> categories = publicCatalogRepository.homeCategories(company.getId());
        List<PublicProductCard> featured = publicCatalogRepository.featuredProducts(company.getId());
        return new HomeResponse(toPublicCompany(company), banners, categories, featured);
    }

    @Transactional(readOnly = true)
    public ProductsResponse products(String rawDomain, Long categoryId, String query, int page, int size) {
        if (page < 0 || size < 1 || size > 60) {
            throw new BusinessException("Paginação inválida");
        }
        Company company = resolveCompany(rawDomain);
        var result = publicCatalogRepository.products(company.getId(), categoryId, query, page, size);
        return new ProductsResponse(toPublicCompany(company), result.items(), result.page(), result.size(), result.totalItems());
    }

    @Transactional(readOnly = true)
    public ProductDetailResponse productDetail(String rawDomain, long productId) {
        Company company = resolveCompany(rawDomain);
        PublicProductDetail detail = publicCatalogRepository.productDetail(company.getId(), productId)
                .orElseThrow(() -> new NotFoundException("Produto não disponível neste catálogo"));
        return new ProductDetailResponse(toPublicCompany(company), detail);
    }

    @Transactional(readOnly = true)
    public ImageContentService.ImagePayload variantPhoto(String rawDomain, long variantId) {
        Company company = resolveCompany(rawDomain);
        String imageUrl = publicCatalogRepository.resolvePublishedVariantImageUrl(company.getId(), variantId)
                .orElseThrow(() -> new NotFoundException("Foto da variação não disponível neste catálogo"));
        return imageContentService.fetchRegisteredImageUrl(imageUrl);
    }

    @Transactional
    public SubmitQuoteResponse submitQuote(String rawDomain, SubmitQuoteRequest request) {
        return submitQuote(rawDomain, request, Map.of(), Map.of(), Map.of());
    }

    @Transactional
    public SubmitQuoteResponse submitQuote(
            String rawDomain,
            SubmitQuoteRequest request,
            Map<Integer, MultipartFile> logoFiles,
            Map<Integer, MultipartFile> composedFiles
    ) {
        return submitQuote(rawDomain, request, logoFiles, composedFiles, Map.of());
    }

    @Transactional
    public SubmitQuoteResponse submitQuote(
            String rawDomain,
            SubmitQuoteRequest request,
            Map<Integer, MultipartFile> logoFiles,
            Map<Integer, MultipartFile> composedFiles,
            Map<Integer, Map<String, MultipartFile>> elementImageFiles
    ) {
        Company company = resolveCompany(rawDomain);
        if (request == null) {
            throw new BusinessException("Dados da solicitação são obrigatórios");
        }
        String name = request.customerName() == null ? "" : request.customerName().trim();
        String email = request.customerEmail() == null ? "" : request.customerEmail().trim();
        String phone = request.customerPhone() == null ? "" : request.customerPhone().trim();
        if (name.isEmpty() || name.length() > 120) {
            throw new BusinessException("Informe seu nome (até 120 caracteres).");
        }
        if (email.isEmpty() || email.length() > 160 || !SIMPLE_EMAIL.matcher(email).matches()) {
            throw new BusinessException("Informe um e-mail válido.");
        }
        if (phone.isEmpty() || phone.length() > 30) {
            throw new BusinessException("Informe seu telefone ou WhatsApp.");
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new BusinessException("Adicione pelo menos um produto ao orçamento antes de enviar.");
        }
        if (request.items().size() > 50) {
            throw new BusinessException("Limite máximo de 50 itens por solicitação.");
        }

        List<GmailQuoteParser.Line> lines = new ArrayList<>();
        BigDecimal estimatedTotal = BigDecimal.ZERO;
        boolean hasPricedItem = false;
        boolean hasConsultativeItems = false;

        for (int idx = 0; idx < request.items().size(); idx++) {
            SubmitQuoteItemRequest item = request.items().get(idx);
            if (item == null || item.productId() == null || item.quantity() == null
                    || item.quantity() < 1 || item.quantity() > 1_000_000) {
                throw new BusinessException("Informe produto e quantidade válida (mínimo 1) para todos os itens.");
            }
            PublicProductDetail detail = publicCatalogRepository.productDetail(company.getId(), item.productId())
                    .orElseThrow(() -> new BusinessException("Um ou mais produtos não estão mais disponíveis neste catálogo."));

            PublicVariant variant;
            if (item.variantId() != null) {
                variant = detail.variants().stream()
                        .filter(v -> v.id().equals(item.variantId()))
                        .findFirst()
                        .orElseThrow(() -> new BusinessException("A variação selecionada não está disponível para o produto " + detail.name() + "."));
            } else {
                variant = detail.variants().isEmpty() ? null : detail.variants().getFirst();
            }

            BigDecimal unitPrice = detail.estimatedPrice();
            BigDecimal lineTotal = null;
            if (unitPrice != null) {
                hasPricedItem = true;
                lineTotal = unitPrice.multiply(BigDecimal.valueOf(item.quantity()));
                estimatedTotal = estimatedTotal.add(lineTotal);
            } else {
                hasConsultativeItems = true;
            }

            String variationLabel = variant == null ? null : formatVariantLabel(variant);
            String sku = (variant != null && variant.reference() != null && !variant.reference().isBlank())
                    ? variant.reference() : detail.reference();

            MultipartFile logoFile = logoFiles != null ? logoFiles.get(idx) : null;
            MultipartFile composedFile = composedFiles != null ? composedFiles.get(idx) : null;
            Map<String, MultipartFile> itemElementFiles = elementImageFiles != null
                    ? elementImageFiles.getOrDefault(idx, Map.of())
                    : Map.of();
            String logoUrl = null;
            String composedUrl = null;
            Double logoPosX = null;
            Double logoPosY = null;
            Double logoScale = null;
            Double logoRotation = null;
            Boolean logoRemoveWhiteBg = null;
            String logoWhiteBgMode = null;
            List<OrderItemCustomText> sanitizedTexts = null;
            List<OrderItemCustomizationElement> sanitizedElements = null;
            Integer productRotation = null;

            SubmitQuoteItemCustomization cust = item.customization();
            List<OrderItemCustomizationElement> rawElements = cust != null ? cust.customizationElements() : null;
            List<OrderItemCustomText> rawTexts = cust != null ? cust.customTexts() : null;
            boolean hasRawElements = rawElements != null && !rawElements.isEmpty();
            boolean hasTexts = rawTexts != null && rawTexts.stream().anyMatch(t -> t != null && t.text() != null && !t.text().isBlank());
            boolean hasLogoFile = logoFile != null && !logoFile.isEmpty();
            boolean hasElementFiles = itemElementFiles != null && !itemElementFiles.isEmpty();
            boolean hasComposedFile = composedFile != null && !composedFile.isEmpty();
            boolean hasCustomization = cust != null || hasLogoFile || hasElementFiles || hasComposedFile;

            if (hasCustomization) {
                if (!hasComposedFile) {
                    throw new BusinessException("Envie a prévia personalizada para os itens personalizados.");
                }
                productRotation = normalizeProductRotation(cust != null ? cust.productRotation() : null);

                if (hasRawElements) {
                    List<OrderItemCustomizationElement> built = new ArrayList<>();
                    int imageCount = 0;
                    int textCount = 0;
                    int seq = 0;
                    for (OrderItemCustomizationElement el : rawElements) {
                        if (el == null || el.type() == null) {
                            continue;
                        }
                        String type = el.type().trim().toUpperCase();
                        if ("IMAGE".equals(type)) {
                            if (++imageCount > 5) {
                                throw new BusinessException("Cada personalização aceita no máximo 5 imagens.");
                            }
                            seq++;
                            String elId = el.id() != null && !el.id().isBlank() ? el.id().trim() : "img-" + seq;
                            MultipartFile elementFile = itemElementFiles != null ? itemElementFiles.get(elId) : null;
                            if ((elementFile == null || elementFile.isEmpty()) && imageCount == 1 && hasLogoFile) {
                                elementFile = logoFile;
                            }
                            if (elementFile == null || elementFile.isEmpty()) {
                                throw new BusinessException("Envie o arquivo de imagem para todos os elementos de imagem da personalização.");
                            }
                            String uploadedUrl = imageStorageService.uploadPrivate(company.getId(), elementFile).url();
                            String fileName = el.fileName() != null && !el.fileName().isBlank()
                                    ? el.fileName().trim()
                                    : elementFile.getOriginalFilename();
                            if (fileName != null && fileName.length() > 255) {
                                fileName = fileName.substring(0, 255);
                            }
                            String mode = resolveWhiteBgMode(el.whiteBgMode(), el.removeWhiteBg());
                            Double cropX = sanitizeCropCoord(el.cropX(), 0.0, 0.95);
                            Double cropY = sanitizeCropCoord(el.cropY(), 0.0, 0.95);
                            Double cropW = sanitizeCropCoord(el.cropW(), 0.05, 1.0);
                            Double cropH = sanitizeCropCoord(el.cropH(), 0.05, 1.0);
                            if (cropX == null || cropY == null || cropW == null || cropH == null) {
                                cropX = null;
                                cropY = null;
                                cropW = null;
                                cropH = null;
                            } else {
                                if (cropX + cropW > 1.0) cropW = Math.max(0.05, 1.0 - cropX);
                                if (cropY + cropH > 1.0) cropH = Math.max(0.05, 1.0 - cropY);
                            }
                            built.add(new OrderItemCustomizationElement(
                                    elId,
                                    "IMAGE",
                                    uploadedUrl,
                                    fileName,
                                    clamp(el.posX(), -0.5, 1.5, 0.5),
                                    clamp(el.posY(), -0.5, 1.5, 0.5),
                                    clamp(el.scale(), 0.02, 3.0, 0.35),
                                    clamp(el.rotation(), -360.0, 360.0, 0.0),
                                    !"NONE".equals(mode),
                                    mode,
                                    null,
                                    null,
                                    null,
                                    null,
                                    cropX,
                                    cropY,
                                    cropW,
                                    cropH
                            ));
                        } else if ("TEXT".equals(type)) {
                            if (el.text() == null || el.text().isBlank()) {
                                continue;
                            }
                            if (++textCount > 20) {
                                throw new BusinessException("Cada personalização aceita no máximo 20 textos.");
                            }
                            seq++;
                            String elId = el.id() != null && !el.id().isBlank() ? el.id().trim() : "txt-" + seq;
                            String trimmedText = el.text().trim();
                            if (trimmedText.length() > 120) {
                                trimmedText = trimmedText.substring(0, 120);
                            }
                            String icon = sanitizeLeadingIcon(el.leadingIcon());
                            built.add(new OrderItemCustomizationElement(
                                    elId,
                                    "TEXT",
                                    null,
                                    null,
                                    clamp(el.posX(), -0.5, 1.5, 0.5),
                                    clamp(el.posY(), -0.5, 1.5, 0.72),
                                    null,
                                    clamp(el.rotation(), -360.0, 360.0, 0.0),
                                    null,
                                    null,
                                    trimmedText,
                                    clamp(el.fontSize(), 0.015, 0.40, 0.055),
                                    el.color() != null && el.color().matches("^#[0-9A-Fa-f]{6}$") ? el.color() : "#111827",
                                    el.fontFamily() != null && !el.fontFamily().isBlank()
                                            ? (el.fontFamily().trim().length() > 80 ? el.fontFamily().trim().substring(0, 80) : el.fontFamily().trim())
                                            : null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    icon
                            ));
                        }
                    }

                    if (built.isEmpty()) {
                        throw new BusinessException("Envie uma logo ou adicione ao menos um texto para personalizar o item.");
                    }

                    composedUrl = imageStorageService.uploadPrivate(company.getId(), composedFile).url();
                    sanitizedElements = built;

                    OrderItemCustomizationElement firstImg = built.stream()
                            .filter(el -> "IMAGE".equals(el.type()))
                            .findFirst()
                            .orElse(null);
                    if (firstImg != null) {
                        logoUrl = firstImg.imageUrl();
                        logoPosX = firstImg.posX();
                        logoPosY = firstImg.posY();
                        logoScale = firstImg.scale();
                        logoRotation = firstImg.rotation();
                        logoWhiteBgMode = firstImg.whiteBgMode();
                        logoRemoveWhiteBg = firstImg.removeWhiteBg();
                    } else {
                        logoWhiteBgMode = "NONE";
                        logoRemoveWhiteBg = false;
                    }
                    List<OrderItemCustomText> derivedTexts = built.stream()
                            .filter(el -> "TEXT".equals(el.type()))
                            .map(el -> new OrderItemCustomText(
                                    el.id(), el.text(), el.posX(), el.posY(), el.fontSize(), el.color(), el.rotation()))
                            .toList();
                    if (!derivedTexts.isEmpty()) {
                        sanitizedTexts = derivedTexts;
                    }
                } else {
                    if (!hasLogoFile && !hasTexts) {
                        throw new BusinessException("Envie uma logo ou adicione ao menos um texto para personalizar o item.");
                    }
                    composedUrl = imageStorageService.uploadPrivate(company.getId(), composedFile).url();
                    List<OrderItemCustomizationElement> builtLegacy = new ArrayList<>();
                    if (hasLogoFile) {
                        logoUrl = imageStorageService.uploadPrivate(company.getId(), logoFile).url();
                        logoPosX = clamp(cust != null ? cust.logoPosX() : null, -0.5, 1.5, 0.5);
                        logoPosY = clamp(cust != null ? cust.logoPosY() : null, -0.5, 1.5, 0.5);
                        logoScale = clamp(cust != null ? cust.logoScale() : null, 0.02, 3.0, 0.35);
                        logoRotation = clamp(cust != null ? cust.logoRotation() : null, -360.0, 360.0, 0.0);
                        logoWhiteBgMode = resolveWhiteBgMode(
                                cust != null ? cust.logoWhiteBgMode() : null,
                                cust != null ? cust.logoRemoveWhiteBg() : null
                        );
                        logoRemoveWhiteBg = !"NONE".equals(logoWhiteBgMode);
                        builtLegacy.add(new OrderItemCustomizationElement(
                                "img-1",
                                "IMAGE",
                                logoUrl,
                                logoFile.getOriginalFilename(),
                                logoPosX,
                                logoPosY,
                                logoScale,
                                logoRotation,
                                logoRemoveWhiteBg,
                                logoWhiteBgMode,
                                null,
                                null,
                                null
                        ));
                    } else {
                        logoWhiteBgMode = "NONE";
                        logoRemoveWhiteBg = false;
                    }
                    if (hasTexts) {
                        sanitizedTexts = rawTexts.stream()
                                .filter(t -> t != null && t.text() != null && !t.text().isBlank())
                                .limit(20)
                                .map(t -> new OrderItemCustomText(
                                        t.id() != null && !t.id().isBlank() ? t.id().trim() : null,
                                        t.text().trim().length() > 120 ? t.text().trim().substring(0, 120) : t.text().trim(),
                                        clamp(t.posX(), -0.5, 1.5, 0.5),
                                        clamp(t.posY(), -0.5, 1.5, 0.72),
                                        clamp(t.fontSize(), 0.015, 0.40, 0.055),
                                        t.color() != null && t.color().matches("^#[0-9A-Fa-f]{6}$") ? t.color() : "#111827",
                                        clamp(t.rotation(), -360.0, 360.0, 0.0)
                                ))
                                .toList();
                        int tIdx = 1;
                        for (OrderItemCustomText t : sanitizedTexts) {
                            builtLegacy.add(new OrderItemCustomizationElement(
                                    t.id() != null && !t.id().isBlank() ? t.id() : "txt-" + tIdx,
                                    "TEXT",
                                    null,
                                    null,
                                    t.posX(),
                                    t.posY(),
                                    null,
                                    t.rotation(),
                                    null,
                                    null,
                                    t.text(),
                                    t.fontSize(),
                                    t.color()
                            ));
                            tIdx++;
                        }
                    }
                    sanitizedElements = builtLegacy;
                }
            }

            lines.add(new GmailQuoteParser.Line(
                    detail.name(),
                    sku,
                    variationLabel,
                    item.quantity(),
                    unitPrice,
                    lineTotal,
                    variant == null ? null : variant.id(),
                    composedUrl,
                    logoUrl,
                    logoPosX,
                    logoPosY,
                    logoScale,
                    logoRotation,
                    logoRemoveWhiteBg,
                    logoWhiteBgMode,
                    sanitizedTexts,
                    productRotation,
                    sanitizedElements
            ));
        }

        BigDecimal totalOrNull = hasPricedItem ? estimatedTotal : null;
        var created = storeQuoteService.createFromPublicSite(
                company.getId(),
                name,
                email,
                phone,
                request.customerCompany(),
                request.customerDocument(),
                request.notes(),
                lines,
                totalOrNull
        );

        return new SubmitQuoteResponse(
                created.quoteId(),
                created.protocol(),
                created.receivedAt(),
                lines.size(),
                totalOrNull,
                hasConsultativeItems
        );
    }

    private static Double clamp(Double value, double min, double max, double fallback) {
        if (value == null || !Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static String resolveWhiteBgMode(String mode, Boolean legacyRemoveWhiteBg) {
        if (mode != null && !mode.isBlank()) {
            String normalized = mode.trim().toUpperCase();
            if ("BACKGROUND".equals(normalized) || "ALL_WHITE".equals(normalized) || "NONE".equals(normalized)) {
                return normalized;
            }
        }
        return Boolean.TRUE.equals(legacyRemoveWhiteBg) ? "BACKGROUND" : "NONE";
    }

    private static int normalizeProductRotation(Integer rotation) {
        if (rotation == null) {
            return 0;
        }
        int mod = Math.floorMod(rotation, 360);
        return switch (mod) {
            case 90, 180, 270 -> mod;
            default -> 0;
        };
    }

    private String formatVariantLabel(PublicVariant variant) {
        List<String> parts = new ArrayList<>();
        if (variant.primaryColor() != null && !variant.primaryColor().isBlank()) {
            parts.add(variant.primaryColor().trim());
        }
        if (variant.secondaryColor() != null && !variant.secondaryColor().isBlank()
                && !variant.secondaryColor().equalsIgnoreCase(variant.primaryColor())) {
            parts.add(variant.secondaryColor().trim());
        }
        if (variant.size() != null && !variant.size().isBlank()) {
            parts.add(variant.size().trim());
        }
        if (!parts.isEmpty()) {
            return String.join(" / ", parts);
        }
        return variant.name();
    }

    @Transactional(readOnly = true)
    public LogoPayload logo(String rawDomain) {
        Company company = resolveCompany(rawDomain);
        if (company.getLogo() == null || company.getLogo().length == 0) {
            throw new NotFoundException("Logo não disponível");
        }
        String contentType = company.getLogoContentType() != null && !company.getLogoContentType().isBlank()
                ? company.getLogoContentType()
                : "image/png";
        return new LogoPayload(company.getLogo(), contentType);
    }

    private Company resolveCompany(String rawDomain) {
        String normalized = PublicDomainNormalizer.normalizeDomain(rawDomain);
        if (normalized == null) {
            throw new NotFoundException("Catálogo indisponível para este domínio");
        }
        return companyRepository.findByPublicDomainIgnoreCaseAndActiveTrue(normalized)
                .orElseThrow(() -> new NotFoundException("Catálogo indisponível para este domínio"));
    }

    private PublicCompany toPublicCompany(Company company) {
        String logoUrl = company.getLogoUrl();
        if ((logoUrl == null || logoUrl.isBlank()) && company.getLogo() != null && company.getLogo().length > 0) {
            String encodedDomain = URLEncoder.encode(company.getPublicDomain(), StandardCharsets.UTF_8);
            logoUrl = "/api/public/catalog/logo?domain=" + encodedDomain;
        }
        return new PublicCompany(
                company.getName(),
                logoUrl,
                company.getPhone(),
                company.getEmail(),
                company.getAddress(),
                company.getPublicPrimaryColor(),
                company.getPublicSecondaryColor(),
                company.getPublicTagline(),
                company.getPublicBusinessHours(),
                company.getPublicWhatsapp(),
                company.getPublicInstagramUrl(),
                company.getPublicFacebookUrl(),
                company.getPublicLinkedinUrl(),
                company.getPublicWebsiteUrl()
        );
    }

    private static Double sanitizeCropCoord(Double value, double min, double max) {
        if (value == null || !Double.isFinite(value)) {
            return null;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static String sanitizeLeadingIcon(String icon) {
        if (icon == null || icon.isBlank()) {
            return null;
        }
        String norm = icon.trim().toUpperCase();
        return switch (norm) {
            case "PHONE", "MOBILE", "WHATSAPP" -> norm;
            default -> null;
        };
    }
}
