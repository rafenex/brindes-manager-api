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
        LocalDateTime acceptedAt,
        String invitationLink
) {
    public InvitationResponse(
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
        this(id, email, companyId, companyName, role, status, expired, createdAt, expiresAt, acceptedAt, null);
    }
}
