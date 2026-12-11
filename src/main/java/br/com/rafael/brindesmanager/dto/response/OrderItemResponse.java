package br.com.rafael.brindesmanager.dto.response;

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
        List<OrderItemOptionResponse> quantityOptions
) {
}