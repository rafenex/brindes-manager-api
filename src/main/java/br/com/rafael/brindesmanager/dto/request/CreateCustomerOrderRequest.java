package br.com.rafael.brindesmanager.dto.request;

import br.com.rafael.brindesmanager.dto.OrderItemCustomText;
import br.com.rafael.brindesmanager.dto.OrderItemCustomizationElement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

public record CreateCustomerOrderRequest(
        Long customerId,
        @Valid CustomerRequest customerDraft,
        @Size(max = 1000) String notes,
        @NotEmpty List<@NotNull @Valid Item> items,
        List<@NotNull @Valid ProductDraft> productDrafts,
        List<@NotNull @Valid CategoryDraft> categoryDrafts
) {
    @AssertTrue(message = "Selecione um cliente existente ou confirme um novo cliente")
    public boolean isCustomerSelectionValid() {
        return (customerId == null) != (customerDraft == null);
    }

    public CreateCustomerOrderRequest {
        productDrafts = productDrafts == null ? List.of() : productDrafts;
        categoryDrafts = categoryDrafts == null ? List.of() : categoryDrafts;
    }

    public record QuantityOption(
            @NotNull(message = "A quantidade da opção é obrigatória")
            @Min(value = 1, message = "A quantidade da opção deve ser maior que zero")
            Integer quantity,
            @DecimalMin(value = "0.01", message = "O preço unitário da opção deve ser maior que zero")
            BigDecimal unitPrice,
            Boolean selected
    ) {
    }

    public record Item(Long productId, String productDraftKey,
                       @NotNull @Min(1) Integer quantity,
                       @DecimalMin("0.01") BigDecimal unitPrice,
                       @Size(max = 500) String customDescription,
                       @Size(max = 2048) String composedImageUrl,
                       @Size(max = 2048) String logoImageUrl,
                       @DecimalMin("-0.5") @DecimalMax("1.5") Double logoPosX,
                       @DecimalMin("-0.5") @DecimalMax("1.5") Double logoPosY,
                       @DecimalMin("0.02") @DecimalMax("3.0") Double logoScale,
                       @DecimalMin("-360.0") @DecimalMax("360.0") Double logoRotation,
                       Boolean logoRemoveWhiteBg,
                       @Pattern(regexp = "NONE|BACKGROUND|ALL_WHITE", message = "Modo de remoção de branco inválido")
                       String logoWhiteBgMode,
                       @Size(max = 20) List<@NotNull @Valid OrderItemCustomText> customTexts,
                       Integer productRotation,
                       @Size(max = 25) List<@NotNull @Valid OrderItemCustomizationElement> customizationElements,
                       List<@NotNull @Valid QuantityOption> quantityOptions) {
        public Item(Long productId, String productDraftKey, Integer quantity, BigDecimal unitPrice, String customDescription) {
            this(productId, productDraftKey, quantity, unitPrice, customDescription,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        }

        public Item(Long productId, String productDraftKey, Integer quantity, BigDecimal unitPrice,
                    String customDescription, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg) {
            this(productId, productDraftKey, quantity, unitPrice, customDescription,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, null, null, null, null, null);
        }

        public Item(Long productId, String productDraftKey, Integer quantity, BigDecimal unitPrice,
                    String customDescription, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, List<QuantityOption> quantityOptions) {
            this(productId, productDraftKey, quantity, unitPrice, customDescription,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, null, null, null, null, quantityOptions);
        }

        public Item(Long productId, String productDraftKey, Integer quantity, BigDecimal unitPrice,
                    String customDescription, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, String logoWhiteBgMode) {
            this(productId, productDraftKey, quantity, unitPrice, customDescription,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, logoWhiteBgMode, null, null, null, null);
        }

        public Item(Long productId, String productDraftKey, Integer quantity, BigDecimal unitPrice,
                    String customDescription, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, String logoWhiteBgMode,
                    List<OrderItemCustomText> customTexts) {
            this(productId, productDraftKey, quantity, unitPrice, customDescription,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, logoWhiteBgMode, customTexts, null, null, null);
        }

        public Item(Long productId, String productDraftKey, Integer quantity, BigDecimal unitPrice,
                    String customDescription, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, String logoWhiteBgMode,
                    List<OrderItemCustomText> customTexts, Integer productRotation) {
            this(productId, productDraftKey, quantity, unitPrice, customDescription,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, logoWhiteBgMode, customTexts, productRotation, null, null);
        }

        public Item(Long productId, String productDraftKey, Integer quantity, BigDecimal unitPrice,
                    String customDescription, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, String logoWhiteBgMode,
                    List<OrderItemCustomText> customTexts, Integer productRotation,
                    List<OrderItemCustomizationElement> customizationElements) {
            this(productId, productDraftKey, quantity, unitPrice, customDescription,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, logoWhiteBgMode, customTexts, productRotation, customizationElements, null);
        }

        @AssertTrue(message = "Escolha um produto existente ou um rascunho")
        public boolean isProductSelectionValid() {
            return exclusive(productId, productDraftKey);
        }

        @AssertTrue(message = "URLs de personalização de logo devem usar http ou https")
        public boolean isLogoUrlsValid() {
            if (!isOptionalHttpUrl(composedImageUrl) || !isOptionalHttpUrl(logoImageUrl)) {
                return false;
            }
            if (customizationElements != null) {
                for (OrderItemCustomizationElement el : customizationElements) {
                    if (el != null && "IMAGE".equals(el.type())) {
                        if (el.imageUrl() == null || el.imageUrl().isBlank() || !isOptionalHttpUrl(el.imageUrl())) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        @AssertTrue(message = "Cada personalização aceita no máximo 5 imagens e 20 textos")
        public boolean isCustomizationLimitsValid() {
            if (customizationElements == null || customizationElements.isEmpty()) {
                return true;
            }
            long imageCount = customizationElements.stream()
                    .filter(el -> el != null && "IMAGE".equals(el.type()))
                    .count();
            long textCount = customizationElements.stream()
                    .filter(el -> el != null && "TEXT".equals(el.type()))
                    .count();
            return imageCount <= 5 && textCount <= 20;
        }

        private static boolean isOptionalHttpUrl(String value) {
            if (value == null || value.isBlank()) {
                return true;
            }
            String trimmed = value.trim().toLowerCase();
            return trimmed.startsWith("http://") || trimmed.startsWith("https://");
        }
    }

    public record ProductDraft(@NotBlank String key,
                               @NotBlank @Size(max = 50) String reference,
                               @NotBlank @Size(max = 150) String name,
                               @NotNull @DecimalMin("0.00") @Digits(integer = 8, fraction = 2)
                               BigDecimal basePrice,
                               @Size(max = 500) String description,
                               @NotNull Long supplierId, Long categoryId, String categoryDraftKey) {
        @AssertTrue(message = "Escolha uma categoria existente ou um rascunho")
        public boolean isCategorySelectionValid() {
            return exclusive(categoryId, categoryDraftKey);
        }
    }

    public record CategoryDraft(@NotBlank String key, @NotBlank @Size(max = 100) String name) {
        public CategoryDraft {
            name = CategoryRequest.normalizeName(name);
        }
    }

    private static boolean exclusive(Long id, String key) {
        return id == null ? key != null && !key.isBlank() : key == null;
    }
}
