package br.com.rafael.brindesmanager.dto.response;

public record AcceptInvitationResponse(
        Long userId,
        String name,
        String email,
        String role,
        String companyName
) {
}
