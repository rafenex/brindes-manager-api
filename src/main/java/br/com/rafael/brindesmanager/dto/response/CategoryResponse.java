package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDateTime;

public record CategoryResponse(
        Long id,
        String name,
        String description,
        Boolean active,
        String source,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
