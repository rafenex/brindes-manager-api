package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateCompanyWithAdminInviteRequest(

        @NotBlank(message = "O nome da empresa é obrigatório")
        @Size(max = 150, message = "O nome da empresa deve ter no máximo 150 caracteres")
        String companyName,

        @NotBlank(message = "O e-mail do administrador é obrigatório")
        @Email(message = "E-mail inválido")
        @Size(max = 160, message = "O e-mail deve ter no máximo 160 caracteres")
        String adminEmail,

        @Size(max = 32, message = "O código da empresa deve ter no máximo 32 caracteres")
        String companyCode,

        @Size(max = 255, message = "O domínio público deve ter no máximo 255 caracteres")
        String publicDomain
) {
    public CreateCompanyWithAdminInviteRequest(String companyName, String adminEmail) {
        this(companyName, adminEmail, null, null);
    }

    public CreateCompanyWithAdminInviteRequest(String companyName, String adminEmail, String companyCode) {
        this(companyName, adminEmail, companyCode, null);
    }
}
