package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDateTime;

public record InvitationMetadataResponse(
        String email,
        String companyName,
        String role,
        LocalDateTime expiresAt
) {
}
