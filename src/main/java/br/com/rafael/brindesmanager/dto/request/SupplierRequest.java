package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record SupplierRequest(
        @NotBlank(message = "Informe o nome do fornecedor") String name,
        String cnpj,
        String phone,
        String email,
        String website,
        String notes,
        @Pattern(regexp = "MANUAL", message = "Somente fornecedores manuais podem ser cadastrados")
        String integrationType
) {
}
