package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record GenerateInstagramPostRequest(
        @NotBlank(message = "Selecione uma foto do catálogo do produto.")
        String referenceImageUrl,

        Long scenarioId,

        @Size(max = 500, message = "A descrição do post deve ter no máximo 500 caracteres.")
        String postDetails,

        @Size(max = 500, message = "A descrição do post deve ter no máximo 500 caracteres.")
        String postDescription
) {
    public GenerateInstagramPostRequest(String referenceImageUrl, Long scenarioId, String postDetails) {
        this(referenceImageUrl, scenarioId, postDetails, null);
    }

    public String effectiveDescription() {
        if (postDescription != null && !postDescription.isBlank()) {
            return postDescription.trim();
        }
        if (postDetails != null && !postDetails.isBlank()) {
            return postDetails.trim();
        }
        return null;
    }
}
