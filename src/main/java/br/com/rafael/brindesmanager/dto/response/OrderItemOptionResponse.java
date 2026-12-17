package br.com.rafael.brindesmanager.dto.response;

import java.math.BigDecimal;

public record OrderItemOptionResponse(
        Long id,
        Integer quantity,
        BigDecimal unitPrice,
        BigDecimal totalPrice,
        Boolean selected
) {
}
