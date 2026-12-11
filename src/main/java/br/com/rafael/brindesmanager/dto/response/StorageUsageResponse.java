package br.com.rafael.brindesmanager.dto.response;

public record StorageUsageResponse(
        long usedBytes,
        long limitBytes,
        long companyUsedBytes,
        long companyImageCount
) {
}
