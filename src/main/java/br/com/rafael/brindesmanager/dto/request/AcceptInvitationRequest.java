package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AcceptInvitationRequest(

        @NotBlank(message = "O nome é obrigatório")
        @Size(max = 120, message = "O nome deve ter no máximo 120 caracteres")
        String name,

        @NotBlank(message = "A senha é obrigatória")
        @Pattern(regexp = "^\\d{4}$", message = "A senha deve conter exatamente 4 dígitos numéricos")
        String password,

        @NotBlank(message = "A confirmação de senha é obrigatória")
        String confirmPassword
) {
}
