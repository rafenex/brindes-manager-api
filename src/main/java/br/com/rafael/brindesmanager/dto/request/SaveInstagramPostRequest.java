package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SaveInstagramPostRequest(
        @NotBlank(message = "A imagem gerada é obrigatória para salvar o post.")
        String imageBase64,

        @Size(max = 50, message = "Tipo de imagem inválido.")
        String imageContentType,

        @Size(max = 5000, message = "A legenda deve ter no máximo 5000 caracteres.")
        String caption,

        Long scenarioId,

        @Size(max = 120, message = "O título do cenário deve ter no máximo 120 caracteres.")
        String scenarioName,

        @NotBlank(message = "A foto de referência do catálogo é obrigatória.")
        String referenceImageUrl,

        @Size(max = 500, message = "A descrição do post deve ter no máximo 500 caracteres.")
        String postDetails
) {}
