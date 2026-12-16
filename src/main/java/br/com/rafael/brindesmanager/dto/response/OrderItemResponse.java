package br.com.rafael.brindesmanager.dto.response;

import br.com.rafael.brindesmanager.dto.OrderItemCustomText;
import br.com.rafael.brindesmanager.dto.OrderItemCustomizationElement;

import java.math.BigDecimal;
import java.util.List;

public record OrderItemResponse(
        Long id,
        Long productId,
        String productReference,
        String productName,
        Integer quantity,
        BigDecimal unitPrice,
        BigDecimal totalPrice,
        String customDescription,
        String variantImageUrl,
        String composedImageUrl,
        String logoImageUrl,
        Double logoPosX,
        Double logoPosY,
        Double logoScale,
        Double logoRotation,
        Boolean logoRemoveWhiteBg,
        String logoWhiteBgMode,
        List<OrderItemCustomText> customTexts,
        Integer productRotation,
        List<OrderItemCustomizationElement> customizationElements,
        List<OrderItemOptionResponse> quantityOptions
) {
    public OrderItemResponse(
            Long id,
            Long productId,
            String productReference,
            String productName,
            Integer quantity,
            BigDecimal unitPrice,
            BigDecimal totalPrice,
            String customDescription,
            String variantImageUrl,
            String composedImageUrl,
            String logoImageUrl,
            Double logoPosX,
            Double logoPosY,
            Double logoScale,
            Double logoRotation,
            Boolean logoRemoveWhiteBg
    ) {
        this(id, productId, productReference, productName, quantity, unitPrice, totalPrice,
                customDescription, variantImageUrl, composedImageUrl, logoImageUrl,
                logoPosX, logoPosY, logoScale, logoRotation, logoRemoveWhiteBg,
                Boolean.TRUE.equals(logoRemoveWhiteBg) ? "BACKGROUND" : "NONE",
                List.of(), 0, List.of(), List.of());
    }

    public OrderItemResponse(
            Long id,
            Long productId,
            String productReference,
            String productName,
            Integer quantity,
            BigDecimal unitPrice,
            BigDecimal totalPrice,
            String customDescription,
            String variantImageUrl,
            String composedImageUrl,
            String logoImageUrl,
            Double logoPosX,
            Double logoPosY,
            Double logoScale,
            Double logoRotation,
            Boolean logoRemoveWhiteBg,
            String logoWhiteBgMode,
            List<OrderItemCustomText> customTexts,
            Integer productRotation
    ) {
        this(id, productId, productReference, productName, quantity, unitPrice, totalPrice,
                customDescription, variantImageUrl, composedImageUrl, logoImageUrl,
                logoPosX, logoPosY, logoScale, logoRotation, logoRemoveWhiteBg,
                logoWhiteBgMode, customTexts, productRotation, List.of(), List.of());
    }
}