package br.com.rafael.brindesmanager.dto.response;

import br.com.rafael.brindesmanager.enums.SupplierIntegrationType;

import java.time.LocalDateTime;

public record SupplierResponse(
        Long id,
        String name,
        String cnpj,
        String phone,
        String email,
        String website,
        String notes,
        SupplierIntegrationType integrationType,
        Boolean active,
        boolean hasProducts,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
