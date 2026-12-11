package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;

public record CreateProductRequest(
        @NotBlank(message = "A referência do produto é obrigatória")
        @Size(max = 50, message = "A referência deve ter no máximo 50 caracteres")
        String reference,

        @NotBlank(message = "O nome do produto é obrigatório")
        @Size(max = 150, message = "O nome deve ter no máximo 150 caracteres")
        String name,

        @Size(max = 500, message = "A descrição deve ter no máximo 500 caracteres")
        String description,

        @NotNull(message = "O preço base é obrigatório")
        @DecimalMin(value = "0.00", message = "O preço base não pode ser negativo")
        @Digits(integer = 8, fraction = 2, message = "O preço base deve ter no máximo 8 dígitos inteiros e 2 decimais")
        BigDecimal basePrice,

        @NotNull Long supplierId,
        Long categoryId,
        @Size(max = 100, message = "O nome da categoria deve ter no máximo 100 caracteres")
        String newCategoryName
) {
    public CreateProductRequest {
        newCategoryName = CategoryRequest.normalizeName(newCategoryName);
    }

    @AssertTrue(message = "Selecione uma categoria existente ou informe um nome válido para uma nova categoria")
    public boolean isCategorySelectionValid() {
        return categoryId == null
                ? newCategoryName != null && !newCategoryName.isBlank()
                : newCategoryName == null;
    }
}
