package br.com.rafael.brindesmanager.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record OrderItemCustomText(
        @Size(max = 64) String id,
        @NotBlank @Size(max = 120) String text,
        @DecimalMin("-0.5") @DecimalMax("1.5") Double posX,
        @DecimalMin("-0.5") @DecimalMax("1.5") Double posY,
        @DecimalMin("0.015") @DecimalMax("0.40") Double fontSize,
        @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "Cor do texto inválida") String color,
        @DecimalMin("-360.0") @DecimalMax("360.0") Double rotation
) {
}
