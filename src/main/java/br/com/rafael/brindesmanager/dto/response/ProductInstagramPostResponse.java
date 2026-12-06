package br.com.rafael.brindesmanager.dto.response;

import java.time.OffsetDateTime;

public record ProductInstagramPostResponse(
        Long id,
        Long productId,
        String imageUrl,
        String caption,
        String scenarioName,
        String referenceImageUrl,
        String postDetails,
        String createdByName,
        OffsetDateTime createdAt
) {}
