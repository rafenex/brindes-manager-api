package br.com.rafael.brindesmanager.dto.response;

import java.time.OffsetDateTime;

public record StoredImageResponse(
        Long id,
        String url,
        String contentType,
        long sizeBytes,
        int width,
        int height,
        OffsetDateTime createdAt
) {
}
