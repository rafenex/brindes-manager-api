package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDateTime;

public record SystemCompanyResponse(
        Long id,
        String name,
        long userCount,
        long pendingAdminInvites,
        LocalDateTime createdAt
) {
}
