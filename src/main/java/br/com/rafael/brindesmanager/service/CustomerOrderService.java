package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.OrderItemCustomText;
import br.com.rafael.brindesmanager.dto.OrderItemCustomizationElement;
import br.com.rafael.brindesmanager.dto.request.CustomerOrderRequest;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateOrderStatusRequest;
import br.com.rafael.brindesmanager.dto.response.CustomerOrderResponse;
import br.com.rafael.brindesmanager.dto.response.OrderItemOptionResponse;
import br.com.rafael.brindesmanager.dto.response.OrderItemResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.CatalogVariant;
import br.com.rafael.brindesmanager.entity.Category;
import br.com.rafael.brindesmanager.entity.Customer;
import br.com.rafael.brindesmanager.entity.CustomerOrder;
import br.com.rafael.brindesmanager.entity.OrderItem;
import br.com.rafael.brindesmanager.entity.OrderItemOption;
import br.com.rafael.brindesmanager.enums.OrderStatus;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.CategoryNameConflictException;
import br.com.rafael.brindesmanager.exception.ProductReferenceConflictException;
import br.com.rafael.brindesmanager.repository.CatalogVariantRepository;
import br.com.rafael.brindesmanager.repository.CustomerOrderRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class CustomerOrderService {

    private static final ObjectMapper CUSTOM_TEXTS_MAPPER = new ObjectMapper();
    private static final TypeReference<List<OrderItemCustomText>> CUSTOM_TEXTS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<OrderItemCustomizationElement>> CUSTOMIZATION_ELEMENTS_TYPE = new TypeReference<>() {};

    private record Snapshot(String reference, String name) {}

    private final CustomerOrderRepository customerOrderRepository;
    private final CurrentUserService currentUserService;
    private final CustomerService customerService;
    private final ManualProductService manualProductService;
    private final CategoryService categoryService;
    private final CatalogVariantRepository variants;
    private final CatalogPricingService pricing;
    private final ImageStorageService imageStorageService;
    private final JdbcTemplate jdbc;

    @Transactional
    public CustomerOrderResponse create(CreateCustomerOrderRequest request) {
        return create(request, currentUserService.getCurrentUser(), false, null, "MANUAL");
    }

    CustomerOrderResponse createFromQuote(CreateCustomerOrderRequest request, AppUser user, long sourceQuoteId) {
        return createFromQuote(request, user, sourceQuoteId, "LOJA_INTEGRADA");
    }

    CustomerOrderResponse createFromQuote(
            CreateCustomerOrderRequest request,
            AppUser user,
            long sourceQuoteId,
            String origin
    ) {
        return create(request, user, true, sourceQuoteId, origin);
    }

    private CustomerOrderResponse create(
            CreateCustomerOrderRequest request,
            AppUser user,
            boolean imported,
            Long sourceQuoteId,
            String origin
    ) {
        long company = user.getCompany().getId();
        Customer customer = request.customerDraft() != null
                ? customerService.createCustomer(request.customerDraft(), user)
                : customerService.findActiveCustomerByIdAndCompany(request.customerId(), company);

        String resolvedOrigin = imported
                ? (origin != null && !origin.isBlank() ? origin : "LOJA_INTEGRADA")
                : "MANUAL";

        CustomerOrder order = CustomerOrder.builder()
                .code(nextOrderCode(company))
                .origin(resolvedOrigin)
                .unread(false)
                .sourceQuoteId(sourceQuoteId)
                .customer(customer)
                .user(user)
                .company(user.getCompany())
                .notes(request.notes())
                .build();

        if (!imported && request.items().stream().anyMatch(item -> item.unitPrice() != null)) {
            pricing.lockCompany(company);
        }
        Map<String, ManualProductService.ResolvedVariant> products =
                createCatalog(request.items(), request.productDrafts(), request.categoryDrafts());
        for (var item : request.items()) {
            ManualProductService.ResolvedVariant product = item.productId() == null
                    ? products.get(item.productDraftKey())
                    : resolveVariant(company, item.productId(), true);
            if (!imported) pricing.initializeFromOrder(company, product.variant(), effectiveUnitPriceForPricing(item));
            addItem(order, product, item, product.reference(), product.name());
        }
        return saveOrder(order);
    }

    private Map<String, ManualProductService.ResolvedVariant> createCatalog(
            List<CreateCustomerOrderRequest.Item> items,
            List<CreateCustomerOrderRequest.ProductDraft> productDrafts,
            List<CreateCustomerOrderRequest.CategoryDraft> categoryDrafts) {
        var products = indexDrafts(productDrafts, CreateCustomerOrderRequest.ProductDraft::key);
        var categories = indexDrafts(categoryDrafts, CreateCustomerOrderRequest.CategoryDraft::key);
        if (!products.keySet().equals(new HashSet<>(items.stream()
                .map(CreateCustomerOrderRequest.Item::productDraftKey).filter(Objects::nonNull).toList()))
                || !categories.keySet().equals(new HashSet<>(products.values().stream()
                .map(CreateCustomerOrderRequest.ProductDraft::categoryDraftKey).filter(Objects::nonNull).toList()))) {
            throw new BusinessException("Há rascunhos sem vínculo ou referências de rascunho inválidas");
        }

        Map<String, Category> createdCategories = new HashMap<>();
        Map<String, ManualProductService.ResolvedVariant> createdProducts = new HashMap<>();
        for (var entry : products.entrySet()) {
            var draft = entry.getValue();
            Category category = draft.categoryId() != null
                    ? categoryService.lockActiveCategory(draft.categoryId())
                    : createdCategories.computeIfAbsent(draft.categoryDraftKey(),
                            key -> createCategory(categories.get(key).name()));
            try {
                createdProducts.put(entry.getKey(), manualProductService.createForOrder(
                        draft.reference(), draft.name(), draft.description(), draft.basePrice(), draft.supplierId(), category));
            } catch (DataIntegrityViolationException ex) {
                if (isConstraint(ex, "uk_catalog_products_manual_reference")
                        || isConstraint(ex, "uk_catalog_variants_manual_reference")) {
                    throw new ProductReferenceConflictException(draft.reference());
                }
                throw ex;
            }
        }
        return createdProducts;
    }

    private Category createCategory(String name) {
        try {
            return categoryService.createForProduct(name);
        } catch (CategoryNameConflictException ex) {
            throw new CategoryNameConflictException(name);
        } catch (DataIntegrityViolationException ex) {
            if (isConstraint(ex, "uk_categories_company_normalized_name")) {
                throw new CategoryNameConflictException(name);
            }
            throw ex;
        }
    }

    private boolean isConstraint(Throwable error, String name) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                    && name.equals(violation.getConstraintName())) {
                return true;
            }
        }
        return false;
    }

    private <T> Map<String, T> indexDrafts(List<T> drafts, Function<T, String> key) {
        Map<String, T> indexed = new LinkedHashMap<>();
        for (T draft : drafts) {
            if (indexed.putIfAbsent(key.apply(draft), draft) != null) {
                throw new BusinessException("Há chaves de rascunho repetidas");
            }
        }
        return indexed;
    }

    @Transactional(readOnly = true)
    public List<CustomerOrderResponse> findAll() {
        Long companyId = currentUserService.getCurrentCompanyId();

        return customerOrderRepository
                .findAllByCompanyIdAndActiveTrueOrderByCreatedAtDesc(companyId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public CustomerOrderResponse findById(Long id) {
        CustomerOrder order = findActiveOrderByIdAndCurrentUser(id);

        boolean fromQuote = "LOJA_INTEGRADA".equals(order.getOrigin()) || "SITE_PROPRIO".equals(order.getOrigin());
        String message = fromQuote ? jdbc.query("""
                select nullif(btrim(draft->>'message'),'') from store_quotes where company_id=? and order_id=?
                """, (row, n) -> row.getString(1), order.getCompany().getId(), id)
                .stream().filter(Objects::nonNull).findFirst().orElse(null) : null;
        return toResponse(order, message);
    }

    @Transactional
    public CustomerOrderResponse update(
            Long id,
            CustomerOrderRequest request
    ) {
        CustomerOrder order =
                findActiveOrderByIdAndCurrentUser(id);

        Customer customer =
                customerService.findCustomerByIdAndCurrentUser(
                        request.customerId()
                );

        long company = currentUserService.getCurrentCompanyId();
        if (request.items().stream().anyMatch(item -> item.unitPrice() != null)) {
            pricing.lockCompany(company);
        }
        Map<String, ManualProductService.ResolvedVariant> products =
                createCatalog(request.items(), request.productDrafts(), request.categoryDrafts());
        Map<Long, Deque<Snapshot>> previous = snapshotsByVariant(order.getItems());
        List<String> previousImageUrls = collectItemLogoUrls(order.getItems());
        order.setCustomer(customer);
        order.setNotes(request.notes());
        order.setUpdatedAt(LocalDateTime.now());

        order.clearItems();

        for (var item : request.items()) {
            ManualProductService.ResolvedVariant product = item.productId() == null
                    ? products.get(item.productDraftKey())
                    : resolveVariant(company, item.productId(),
                            !previous.containsKey(item.productId()));
            Snapshot snapshot = nextSnapshot(previous, product);
            if ("MANUAL".equals(order.getOrigin())) pricing.initializeFromOrder(company, product.variant(), effectiveUnitPriceForPricing(item));
            addItem(order, product, item, snapshot.reference(), snapshot.name());
        }
        if (requiresSelectedQuantityOption(order.getStatus())) {
            validateAllMultipleOptionsSelected(order);
        }
        CustomerOrderResponse response = saveOrder(order);
        scheduleRemovedItemImageCleanup(company, previousImageUrls, order.getItems());
        return response;
    }

    private ManualProductService.ResolvedVariant resolveVariant(long company, long id, boolean activeOnly) {
        CatalogVariant variant = variants.findForOrder(company, id, activeOnly)
                .orElseThrow(() -> new NotFoundException("Produto não encontrado"));
        var label = variants.orderLabel(company, id);
        return new ManualProductService.ResolvedVariant(variant, label.getReference(), label.getName());
    }

    private Map<Long, Deque<Snapshot>> snapshotsByVariant(List<OrderItem> items) {
        Map<Long, Deque<Snapshot>> snapshots = new HashMap<>();
        for (OrderItem item : items) {
            snapshots.computeIfAbsent(item.getCatalogVariant().getId(), key -> new ArrayDeque<>())
                    .addLast(new Snapshot(item.getProductReference(), item.getProductName()));
        }
        return snapshots;
    }

    private Snapshot nextSnapshot(Map<Long, Deque<Snapshot>> snapshots,
                                  ManualProductService.ResolvedVariant product) {
        Deque<Snapshot> queue = snapshots.get(product.variant().getId());
        if (queue == null || queue.isEmpty()) {
            return new Snapshot(product.reference(), product.name());
        }
        Snapshot previous = queue.removeFirst();
        if (queue.isEmpty()) {
            snapshots.remove(product.variant().getId());
        }
        return new Snapshot(
                previous.reference() != null ? previous.reference() : product.reference(),
                previous.name() != null ? previous.name() : product.name());
    }

    private void addItem(CustomerOrder order, ManualProductService.ResolvedVariant product,
                         CreateCustomerOrderRequest.Item item, String reference, String name) {
        String composedUrl = normalizeUrl(item.composedImageUrl());
        List<OrderItemCustomizationElement> sanitizedElements = sanitizeCustomizationElements(item.customizationElements());

        String logoUrl;
        Double logoPosX;
        Double logoPosY;
        Double logoScale;
        Double logoRotation;
        String whiteBgMode;
        List<OrderItemCustomText> sanitizedTexts;

        if (!sanitizedElements.isEmpty()) {
            OrderItemCustomizationElement firstImage = sanitizedElements.stream()
                    .filter(el -> "IMAGE".equals(el.type()))
                    .findFirst()
                    .orElse(null);
            if (firstImage != null) {
                logoUrl = firstImage.imageUrl();
                logoPosX = firstImage.posX();
                logoPosY = firstImage.posY();
                logoScale = firstImage.scale();
                logoRotation = firstImage.rotation();
                whiteBgMode = resolveWhiteBgMode(firstImage.whiteBgMode(), firstImage.removeWhiteBg());
            } else {
                logoUrl = null;
                logoPosX = null;
                logoPosY = null;
                logoScale = null;
                logoRotation = null;
                whiteBgMode = "NONE";
            }
            sanitizedTexts = sanitizedElements.stream()
                    .filter(el -> "TEXT".equals(el.type()))
                    .map(el -> new OrderItemCustomText(
                            el.id(), el.text(), el.posX(), el.posY(), el.fontSize(), el.color(), el.rotation()))
                    .toList();
        } else {
            logoUrl = normalizeUrl(item.logoImageUrl());
            sanitizedTexts = sanitizeCustomTexts(item.customTexts());
            boolean hasLogo = logoUrl != null;
            whiteBgMode = hasLogo
                    ? resolveWhiteBgMode(item.logoWhiteBgMode(), item.logoRemoveWhiteBg())
                    : "NONE";
            logoPosX = hasLogo ? item.logoPosX() : null;
            logoPosY = hasLogo ? item.logoPosY() : null;
            logoScale = hasLogo ? item.logoScale() : null;
            logoRotation = hasLogo ? item.logoRotation() : null;
            sanitizedElements = buildLegacyElements(logoUrl, logoPosX, logoPosY, logoScale, logoRotation, whiteBgMode, sanitizedTexts);
        }

        List<CreateCustomerOrderRequest.QuantityOption> requestedOptions =
                item.quantityOptions() == null ? List.of() : item.quantityOptions();

        Integer effectiveQuantity;
        BigDecimal effectiveUnitPrice;
        BigDecimal effectiveTotalPrice;
        List<OrderItemOption> builtOptions = new java.util.ArrayList<>();

        if (requestedOptions.size() > 1) {
            java.util.Set<Integer> seenQuantities = new HashSet<>();
            OrderItemOption selectedOption = null;
            int sortOrder = 0;
            for (var opt : requestedOptions) {
                if (!seenQuantities.add(opt.quantity())) {
                    throw new BusinessException("Não é permitido repetir a mesma quantidade alternativa no mesmo item.");
                }
                boolean isSelected = Boolean.TRUE.equals(opt.selected());
                OrderItemOption entity = OrderItemOption.builder()
                        .quantity(opt.quantity())
                        .unitPrice(opt.unitPrice())
                        .totalPrice(calculateItemTotal(opt.quantity(), opt.unitPrice()))
                        .selected(isSelected)
                        .sortOrder(sortOrder++)
                        .build();
                if (isSelected) {
                    if (selectedOption != null) {
                        throw new BusinessException("Selecione apenas uma quantidade escolhida por item.");
                    }
                    selectedOption = entity;
                }
                builtOptions.add(entity);
            }
            if (selectedOption != null) {
                effectiveQuantity = selectedOption.getQuantity();
                effectiveUnitPrice = selectedOption.getUnitPrice();
                effectiveTotalPrice = selectedOption.getTotalPrice();
            } else {
                effectiveQuantity = builtOptions.get(0).getQuantity();
                effectiveUnitPrice = null;
                effectiveTotalPrice = null;
            }
        } else if (requestedOptions.size() == 1) {
            var single = requestedOptions.get(0);
            effectiveQuantity = single.quantity();
            effectiveUnitPrice = single.unitPrice();
            effectiveTotalPrice = calculateItemTotal(effectiveQuantity, effectiveUnitPrice);
        } else {
            effectiveQuantity = item.quantity();
            effectiveUnitPrice = item.unitPrice();
            effectiveTotalPrice = calculateItemTotal(effectiveQuantity, effectiveUnitPrice);
        }

        OrderItem orderItem = OrderItem.builder()
                .catalogVariant(product.variant())
                .productReference(reference)
                .productName(name)
                .quantity(effectiveQuantity)
                .unitPrice(effectiveUnitPrice)
                .totalPrice(effectiveTotalPrice)
                .customDescription(item.customDescription())
                .composedImageUrl(composedUrl)
                .logoImageUrl(logoUrl)
                .logoPosX(logoPosX)
                .logoPosY(logoPosY)
                .logoScale(logoScale)
                .logoRotation(logoRotation)
                .logoRemoveWhiteBg(!"NONE".equals(whiteBgMode))
                .logoWhiteBgMode(whiteBgMode)
                .customTextsJson(serializeCustomTexts(sanitizedTexts))
                .customizationElementsJson(serializeCustomizationElements(sanitizedElements))
                .productRotation(normalizeProductRotation(item.productRotation()))
                .build();

        for (OrderItemOption option : builtOptions) {
            orderItem.addQuantityOption(option);
        }

        order.addItem(orderItem);
    }

    private BigDecimal effectiveUnitPriceForPricing(CreateCustomerOrderRequest.Item item) {
        List<CreateCustomerOrderRequest.QuantityOption> options = item.quantityOptions();
        if (options == null || options.isEmpty()) {
            return item.unitPrice();
        }
        if (options.size() == 1) {
            return options.get(0).unitPrice();
        }
        return options.stream()
                .filter(opt -> Boolean.TRUE.equals(opt.selected()))
                .map(CreateCustomerOrderRequest.QuantityOption::unitPrice)
                .findFirst()
                .orElse(null);
    }

    private boolean requiresSelectedQuantityOption(OrderStatus status) {
        return status == OrderStatus.APPROVED
                || status == OrderStatus.IN_PRODUCTION
                || status == OrderStatus.DELIVERED
                || status == OrderStatus.PAID;
    }

    private void validateAllMultipleOptionsSelected(CustomerOrder order) {
        boolean hasUnresolved = order.getItems().stream()
                .anyMatch(item -> item.hasMultipleOptions() && item.findSelectedOption().isEmpty());
        if (hasUnresolved) {
            throw new BusinessException(
                    "Selecione a quantidade escolhida para todos os itens com opções alternativas antes de aprovar o pedido."
            );
        }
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

    private static List<OrderItemCustomText> sanitizeCustomTexts(List<OrderItemCustomText> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        return texts.stream()
                .filter(Objects::nonNull)
                .filter(t -> t.text() != null && !t.text().isBlank())
                .limit(20)
                .map(t -> new OrderItemCustomText(
                        t.id() != null && !t.id().isBlank() ? t.id().trim() : null,
                        t.text().trim(),
                        t.posX() != null && Double.isFinite(t.posX()) ? Math.max(-0.5, Math.min(1.5, t.posX())) : 0.5,
                        t.posY() != null && Double.isFinite(t.posY()) ? Math.max(-0.5, Math.min(1.5, t.posY())) : 0.72,
                        t.fontSize() != null && Double.isFinite(t.fontSize()) ? Math.max(0.015, Math.min(0.40, t.fontSize())) : 0.055,
                        t.color() != null && t.color().matches("^#[0-9A-Fa-f]{6}$") ? t.color() : "#111827",
                        t.rotation() != null && Double.isFinite(t.rotation()) ? Math.max(-360.0, Math.min(360.0, t.rotation())) : 0.0
                ))
                .toList();
    }

    private static String serializeCustomTexts(List<OrderItemCustomText> texts) {
        if (texts == null || texts.isEmpty()) {
            return null;
        }
        try {
            return CUSTOM_TEXTS_MAPPER.writeValueAsString(texts);
        } catch (Exception ex) {
            return null;
        }
    }

    private static List<OrderItemCustomText> parseCustomTexts(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<OrderItemCustomText> parsed = CUSTOM_TEXTS_MAPPER.readValue(json, CUSTOM_TEXTS_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static List<OrderItemCustomizationElement> sanitizeCustomizationElements(
            List<OrderItemCustomizationElement> elements) {
        if (elements == null || elements.isEmpty()) {
            return List.of();
        }
        List<OrderItemCustomizationElement> result = new java.util.ArrayList<>();
        int imageCount = 0;
        int textCount = 0;
        int seq = 0;
        for (OrderItemCustomizationElement el : elements) {
            if (el == null || el.type() == null) {
                continue;
            }
            String type = el.type().trim().toUpperCase();
            if ("IMAGE".equals(type)) {
                String url = normalizeUrl(el.imageUrl());
                if (url == null) {
                    continue;
                }
                if (++imageCount > 5) {
                    throw new BusinessException("Cada personalização aceita no máximo 5 imagens.");
                }
                seq++;
                String id = el.id() != null && !el.id().isBlank() ? el.id().trim() : "img-" + seq;
                String fileName = el.fileName() != null && !el.fileName().isBlank()
                        ? (el.fileName().trim().length() > 255 ? el.fileName().trim().substring(0, 255) : el.fileName().trim())
                        : null;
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
                result.add(new OrderItemCustomizationElement(
                        id,
                        "IMAGE",
                        url,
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
                String id = el.id() != null && !el.id().isBlank() ? el.id().trim() : "txt-" + seq;
                String trimmedText = el.text().trim();
                if (trimmedText.length() > 120) {
                    trimmedText = trimmedText.substring(0, 120);
                }
                String icon = sanitizeLeadingIcon(el.leadingIcon());
                result.add(new OrderItemCustomizationElement(
                        id,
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
        return result;
    }

    private static List<OrderItemCustomizationElement> buildLegacyElements(
            String logoUrl,
            Double logoPosX,
            Double logoPosY,
            Double logoScale,
            Double logoRotation,
            String whiteBgMode,
            List<OrderItemCustomText> texts) {
        List<OrderItemCustomizationElement> result = new java.util.ArrayList<>();
        if (logoUrl != null && !logoUrl.isBlank()) {
            String mode = resolveWhiteBgMode(whiteBgMode, null);
            result.add(new OrderItemCustomizationElement(
                    "img-1",
                    "IMAGE",
                    logoUrl,
                    null,
                    clamp(logoPosX, -0.5, 1.5, 0.5),
                    clamp(logoPosY, -0.5, 1.5, 0.5),
                    clamp(logoScale, 0.02, 3.0, 0.35),
                    clamp(logoRotation, -360.0, 360.0, 0.0),
                    !"NONE".equals(mode),
                    mode,
                    null,
                    null,
                    null
            ));
        }
        if (texts != null) {
            int idx = 1;
            for (OrderItemCustomText t : texts) {
                if (t == null || t.text() == null || t.text().isBlank()) {
                    continue;
                }
                result.add(new OrderItemCustomizationElement(
                        t.id() != null && !t.id().isBlank() ? t.id().trim() : "txt-" + idx,
                        "TEXT",
                        null,
                        null,
                        clamp(t.posX(), -0.5, 1.5, 0.5),
                        clamp(t.posY(), -0.5, 1.5, 0.72),
                        null,
                        clamp(t.rotation(), -360.0, 360.0, 0.0),
                        null,
                        null,
                        t.text().trim(),
                        clamp(t.fontSize(), 0.015, 0.40, 0.055),
                        t.color() != null && t.color().matches("^#[0-9A-Fa-f]{6}$") ? t.color() : "#111827"
                ));
                idx++;
            }
        }
        return result;
    }

    private static String serializeCustomizationElements(List<OrderItemCustomizationElement> elements) {
        if (elements == null || elements.isEmpty()) {
            return null;
        }
        try {
            return CUSTOM_TEXTS_MAPPER.writeValueAsString(elements);
        } catch (Exception ex) {
            return null;
        }
    }

    private static List<OrderItemCustomizationElement> parseCustomizationElements(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<OrderItemCustomizationElement> parsed = CUSTOM_TEXTS_MAPPER.readValue(json, CUSTOMIZATION_ELEMENTS_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static double clamp(Double value, double min, double max, double fallback) {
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

    private static String normalizeUrl(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private List<String> collectItemLogoUrls(List<OrderItem> items) {
        List<String> urls = new java.util.ArrayList<>();
        for (OrderItem item : items) {
            if (item.getComposedImageUrl() != null && !item.getComposedImageUrl().isBlank()) {
                urls.add(item.getComposedImageUrl().trim());
            }
            if (item.getLogoImageUrl() != null && !item.getLogoImageUrl().isBlank()) {
                urls.add(item.getLogoImageUrl().trim());
            }
            for (OrderItemCustomizationElement el : parseCustomizationElements(item.getCustomizationElementsJson())) {
                if ("IMAGE".equals(el.type()) && el.imageUrl() != null && !el.imageUrl().isBlank()) {
                    urls.add(el.imageUrl().trim());
                }
            }
        }
        return urls;
    }

    private void scheduleRemovedItemImageCleanup(long companyId, List<String> previousUrls, List<OrderItem> currentItems) {
        if (previousUrls.isEmpty()) {
            return;
        }
        java.util.Set<String> currentUrls = new HashSet<>(collectItemLogoUrls(currentItems));
        List<String> removed = previousUrls.stream()
                .filter(url -> !currentUrls.contains(url))
                .toList();
        if (!removed.isEmpty()) {
            imageStorageService.scheduleCleanupAfterCommit(companyId, removed);
        }
    }

    private CustomerOrderResponse saveOrder(CustomerOrder order) {
        order.setTotalAmount(
                calculateOrderTotal(order.getItems())
        );

        CustomerOrder updatedOrder =
                customerOrderRepository.save(order);

        return toResponse(updatedOrder);
    }

    @Transactional
    public CustomerOrderResponse updateStatus(
            Long id,
            UpdateOrderStatusRequest request
    ) {
        CustomerOrder order =
                findActiveOrderByIdAndCurrentUser(id);

        if (requiresSelectedQuantityOption(request.status())) {
            validateAllMultipleOptionsSelected(order);
        }

        order.setStatus(request.status());
        order.setUpdatedAt(LocalDateTime.now());

        CustomerOrder updatedOrder =
                customerOrderRepository.save(order);

        return toResponse(updatedOrder);
    }

    @Transactional
    public void delete(Long id) {
        CustomerOrder order =
                findActiveOrderByIdAndCurrentUser(id);

        order.setActive(false);
        order.setUpdatedAt(LocalDateTime.now());

        customerOrderRepository.save(order);
        jdbc.update("""
                update store_quotes set order_id = null, status = 'PENDING'
                where company_id = ? and order_id = ?
                """, order.getCompany().getId(), order.getId());
        List<String> itemLogoUrls = collectItemLogoUrls(order.getItems());
        if (!itemLogoUrls.isEmpty()) {
            imageStorageService.scheduleCleanupAfterCommit(order.getCompany().getId(), itemLogoUrls);
        }
    }

    public CustomerOrder findActiveOrderByIdAndCurrentUser(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();

        return customerOrderRepository
                .findByIdAndCompanyIdAndActiveTrue(id, companyId)
                .orElseThrow(() ->
                        new NotFoundException("Pedido não encontrado")
                );
    }

    private BigDecimal calculateItemTotal(
            Integer quantity,
            BigDecimal unitPrice
    ) {
        if (unitPrice == null) {
            return null;
        }
        return unitPrice.multiply(
                BigDecimal.valueOf(quantity)
        );
    }

    private BigDecimal calculateOrderTotal(List<OrderItem> items) {
        BigDecimal total = BigDecimal.ZERO;
        for (OrderItem item : items) {
            if (item.hasMultipleOptions() && item.findSelectedOption().isEmpty()) {
                return null;
            }
            if (item.getTotalPrice() == null) {
                return null;
            }
            total = total.add(item.getTotalPrice());
        }
        return total;
    }

    private String nextOrderCode(long companyId) {
        Long nextNumber = jdbc.queryForObject("""
                insert into company_order_sequences (company_id, last_number)
                values (?, 1)
                on conflict (company_id) do update
                set last_number = company_order_sequences.last_number + 1
                returning last_number
                """, Long.class, companyId);
        return String.format("%06d", nextNumber);
    }

    private CustomerOrderResponse toResponse(CustomerOrder order) {
        return toResponse(order, null);
    }

    public Map<Long, String> resolveVariantImageUrls(long companyId, java.util.Collection<Long> variantIds) {
        if (variantIds == null || variantIds.isEmpty()) {
            return Map.of();
        }
        Long[] ids = variantIds.stream().filter(Objects::nonNull).distinct().toArray(Long[]::new);
        if (ids.length == 0) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    select v.id,
                           coalesce(
                               case when cv.simple and cp.image_urls is not null then cp.image_urls->>0
                                    when cv.image_urls is null then v.image_url
                                    else cv.image_urls->>0 end,
                               v.image_url,
                               cp.image_urls->>0
                           ) as image_url
                    from catalog_variants v
                    join catalog_products p on p.id = v.product_id
                    join catalog_company_products cp on cp.product_id = p.id and cp.company_id = ?
                    join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                    where v.id = any (?) and (p.source = 'XBZ' or p.owner_company_id = ?)
                    """);
            statement.setLong(1, companyId);
            statement.setArray(2, connection.createArrayOf("bigint", ids));
            statement.setLong(3, companyId);
            return statement;
        }, rs -> {
            String url = rs.getString("image_url");
            if (url != null && !url.isBlank()) {
                result.put(rs.getLong("id"), url.trim());
            }
        });
        return result;
    }

    private CustomerOrderResponse toResponse(CustomerOrder order, String customerMessage) {
        List<Long> variantIds = order.getItems().stream()
                .map(item -> item.getCatalogVariant() != null ? item.getCatalogVariant().getId() : null)
                .filter(Objects::nonNull)
                .toList();
        Map<Long, String> variantImages = order.getCompany() != null && order.getCompany().getId() != null
                ? resolveVariantImageUrls(order.getCompany().getId(), variantIds)
                : Map.of();

        List<OrderItemResponse> items = order.getItems()
                .stream()
                .map(item -> toItemResponse(item, variantImages))
                .toList();

        return new CustomerOrderResponse(
                order.getId(),
                order.getCode(),
                order.getCustomer().getId(),
                order.getCustomer().getName(),
                order.getCustomer().getCompanyName(),
                order.getUser().getId(),
                order.getStatus().name(),
                order.getOrigin(),
                order.isUnread(),
                order.getTotalAmount(),
                order.getNotes(),
                customerMessage,
                order.getActive(),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                items
        );
    }

    private OrderItemResponse toItemResponse(OrderItem item, Map<Long, String> variantImages) {
        CatalogVariant variant = item.getCatalogVariant();
        String variantImageUrl = variantImages.getOrDefault(variant.getId(), variant.getImageUrl());
        String whiteBgMode = resolveWhiteBgMode(item.getLogoWhiteBgMode(), item.getLogoRemoveWhiteBg());
        List<OrderItemCustomText> customTexts = parseCustomTexts(item.getCustomTextsJson());
        List<OrderItemCustomizationElement> elements = parseCustomizationElements(item.getCustomizationElementsJson());
        if (elements.isEmpty()) {
            elements = buildLegacyElements(
                    item.getLogoImageUrl(),
                    item.getLogoPosX(),
                    item.getLogoPosY(),
                    item.getLogoScale(),
                    item.getLogoRotation(),
                    whiteBgMode,
                    customTexts
            );
        }
        List<OrderItemOptionResponse> options = item.getQuantityOptions() == null
                ? List.of()
                : item.getQuantityOptions().stream()
                .map(opt -> new OrderItemOptionResponse(
                        opt.getId(),
                        opt.getQuantity(),
                        opt.getUnitPrice(),
                        opt.getTotalPrice(),
                        opt.isSelectedOption()
                ))
                .toList();
        return new OrderItemResponse(
                item.getId(),
                variant.getId(),
                item.getProductReference(),
                item.getProductName(),
                item.getQuantity(),
                item.getUnitPrice(),
                item.getTotalPrice(),
                item.getCustomDescription(),
                variantImageUrl,
                item.getComposedImageUrl(),
                item.getLogoImageUrl(),
                item.getLogoPosX(),
                item.getLogoPosY(),
                item.getLogoScale(),
                item.getLogoRotation(),
                Boolean.TRUE.equals(item.getLogoRemoveWhiteBg()),
                whiteBgMode,
                customTexts,
                normalizeProductRotation(item.getProductRotation()),
                elements,
                options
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
