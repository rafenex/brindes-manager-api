package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record SupplierRequest(
        @NotBlank(message = "Informe o nome do fornecedor") String name,
        String cnpj,
        String phone,
        String email,
        String website,
        String notes,
        @NotNull(message = "Informe o tipo de integração")
        @Pattern(regexp = "MANUAL|XBZ", message = "O tipo de integração deve ser MANUAL ou XBZ")
        String integrationType
) {
}
