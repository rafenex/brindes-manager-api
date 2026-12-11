package br.com.rafael.brindesmanager.dto.response;

public record InstagramPostGenerateResponse(
        String imageBase64,
        String imageContentType,
        int width,
        int height,
        String caption,
        boolean captionGenerated,
        String captionWarning,
        Long scenarioId,
        String scenarioName,
        String referenceImageUrl,
        InstagramPostQuotaResponse quota
) {}
