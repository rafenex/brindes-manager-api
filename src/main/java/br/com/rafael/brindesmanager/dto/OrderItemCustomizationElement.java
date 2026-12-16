package br.com.rafael.brindesmanager.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record OrderItemCustomizationElement(
        @Size(max = 64) String id,
        @NotBlank @Pattern(regexp = "IMAGE|TEXT", message = "Tipo de elemento inválido") String type,
        @Size(max = 2048) String imageUrl,
        @Size(max = 255) String fileName,
        @DecimalMin("-0.5") @DecimalMax("1.5") Double posX,
        @DecimalMin("-0.5") @DecimalMax("1.5") Double posY,
        @DecimalMin("0.02") @DecimalMax("3.0") Double scale,
        @DecimalMin("-360.0") @DecimalMax("360.0") Double rotation,
        Boolean removeWhiteBg,
        @Pattern(regexp = "NONE|BACKGROUND|ALL_WHITE", message = "Modo de remoção de branco inválido") String whiteBgMode,
        @Size(max = 120) String text,
        @DecimalMin("0.015") @DecimalMax("0.40") Double fontSize,
        @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "Cor do texto inválida") String color,
        @Size(max = 80) String fontFamily,
        @DecimalMin("0.0") @DecimalMax("0.95") Double cropX,
        @DecimalMin("0.0") @DecimalMax("0.95") Double cropY,
        @DecimalMin("0.05") @DecimalMax("1.0") Double cropW,
        @DecimalMin("0.05") @DecimalMax("1.0") Double cropH,
        @Pattern(regexp = "NONE|PHONE|MOBILE|WHATSAPP", message = "Ícone de texto inválido") String leadingIcon
) {
    public OrderItemCustomizationElement(
            String id, String type, String imageUrl, String fileName,
            Double posX, Double posY, Double scale, Double rotation,
            Boolean removeWhiteBg, String whiteBgMode,
            String text, Double fontSize, String color, String fontFamily,
            Double cropX, Double cropY, Double cropW, Double cropH) {
        this(id, type, imageUrl, fileName, posX, posY, scale, rotation,
                removeWhiteBg, whiteBgMode, text, fontSize, color, fontFamily, cropX, cropY, cropW, cropH, null);
    }

    public OrderItemCustomizationElement(
            String id, String type, String imageUrl, String fileName,
            Double posX, Double posY, Double scale, Double rotation,
            Boolean removeWhiteBg, String whiteBgMode,
            String text, Double fontSize, String color, String fontFamily) {
        this(id, type, imageUrl, fileName, posX, posY, scale, rotation,
                removeWhiteBg, whiteBgMode, text, fontSize, color, fontFamily, null, null, null, null, null);
    }

    public OrderItemCustomizationElement(
            String id, String type, String imageUrl, String fileName,
            Double posX, Double posY, Double scale, Double rotation,
            Boolean removeWhiteBg, String whiteBgMode,
            String text, Double fontSize, String color) {
        this(id, type, imageUrl, fileName, posX, posY, scale, rotation,
                removeWhiteBg, whiteBgMode, text, fontSize, color, null, null, null, null, null, null);
    }
}
