package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record GenerateInstagramPostRequest(
        @NotBlank(message = "Selecione uma foto do catálogo do produto.")
        String referenceImageUrl,

        @NotNull(message = "Selecione um cenário para o post.")
        Long scenarioId,

        @Size(max = 500, message = "Os detalhes do post devem ter no máximo 500 caracteres.")
        String postDetails
) {}
