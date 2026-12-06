package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record InstagramPostScenarioRequest(
        @NotBlank(message = "Informe o nome do cenário.")
        @Size(min = 2, max = 120, message = "O nome do cenário deve ter entre 2 e 120 caracteres.")
        String name,

        @NotBlank(message = "Informe a descrição da cena.")
        @Size(min = 5, max = 1000, message = "A descrição da cena deve ter entre 5 e 1000 caracteres.")
        String description
) {}
