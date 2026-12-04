package br.com.rafael.brindesmanager.dto.request;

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

    public record Item(Long productId, String productDraftKey,
                       @NotNull @Min(1) Integer quantity,
                       @DecimalMin("0.01") BigDecimal unitPrice,
                       @Size(max = 500) String customDescription) {
        @AssertTrue(message = "Escolha um produto existente ou um rascunho")
        public boolean isProductSelectionValid() {
            return exclusive(productId, productDraftKey);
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
