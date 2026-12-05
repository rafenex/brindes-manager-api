package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDateTime;

public record InvitationResponse(
        Long id,
        String email,
        Long companyId,
        String companyName,
        String role,
        String status,
        boolean expired,
        LocalDateTime createdAt,
        LocalDateTime expiresAt,
        LocalDateTime acceptedAt
) {
}
