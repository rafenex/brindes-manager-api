package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDateTime;

public record CategoryResponse(
        Long id,
        String name,
        String description,
        String imageUrl,
        Boolean active,
        String source,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public CategoryResponse(Long id, String name, String description, Boolean active, String source,
                            LocalDateTime createdAt, LocalDateTime updatedAt) {
        this(id, name, description, null, active, source, createdAt, updatedAt);
    }
}
