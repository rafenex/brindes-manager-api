package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDateTime;

public record SystemCompanyResponse(
        Long id,
        String name,
        String code,
        long userCount,
        long pendingAdminInvites,
        LocalDateTime createdAt
) {
    public SystemCompanyResponse(Long id, String name, long userCount, long pendingAdminInvites, LocalDateTime createdAt) {
        this(id, name, null, userCount, pendingAdminInvites, createdAt);
    }
}
