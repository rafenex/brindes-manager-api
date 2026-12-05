package br.com.rafael.brindesmanager.dto.response;

public record CompanyWithInviteResponse(
        SystemCompanyResponse company,
        InvitationResponse invitation
) {
}
