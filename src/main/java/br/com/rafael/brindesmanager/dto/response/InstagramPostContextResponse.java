package br.com.rafael.brindesmanager.dto.response;

import java.util.List;

public record InstagramPostContextResponse(
        long productId,
        String productName,
        String productReference,
        String companyName,
        List<CatalogPhoto> catalogPhotos,
        List<InstagramPostScenarioResponse> scenarios,
        InstagramPostQuotaResponse quota
) {
    public record CatalogPhoto(
            String url,
            String label,
            String source
    ) {}
}
