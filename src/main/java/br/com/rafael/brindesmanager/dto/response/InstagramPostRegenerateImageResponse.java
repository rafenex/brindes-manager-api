package br.com.rafael.brindesmanager.dto.response;

public record InstagramPostRegenerateImageResponse(
        String imageBase64,
        String imageContentType,
        int width,
        int height,
        InstagramPostQuotaResponse quota
) {}
