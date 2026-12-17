package br.com.rafael.brindesmanager.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CategoryRequest(

        @NotBlank(message = "O nome da categoria é obrigatório")
        @Size(max = 100, message = "O nome deve ter no máximo 100 caracteres")
        String name,

        @Size(max = 255, message = "A descrição deve ter no máximo 255 caracteres")
        String description,

        @Size(max = 2048, message = "A URL da imagem deve ter no máximo 2048 caracteres")
        String imageUrl
) {
    public CategoryRequest {
        name = normalizeName(name);
    }

    public CategoryRequest(String name, String description) {
        this(name, description, null);
    }

    public static String normalizeName(String name) {
        return name == null ? null : name.replaceAll("^ +| +$", "");
    }
}
