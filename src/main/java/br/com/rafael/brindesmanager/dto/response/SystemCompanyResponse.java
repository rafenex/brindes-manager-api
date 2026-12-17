package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDateTime;

public record SystemCompanyResponse(
        Long id,
        String name,
        String code,
        String publicDomain,
        long userCount,
        long pendingAdminInvites,
        LocalDateTime createdAt
) {
    public SystemCompanyResponse(Long id, String name, long userCount, long pendingAdminInvites, LocalDateTime createdAt) {
        this(id, name, null, null, userCount, pendingAdminInvites, createdAt);
    }

    public SystemCompanyResponse(Long id, String name, String code, long userCount, long pendingAdminInvites, LocalDateTime createdAt) {
        this(id, name, code, null, userCount, pendingAdminInvites, createdAt);
    }
}
