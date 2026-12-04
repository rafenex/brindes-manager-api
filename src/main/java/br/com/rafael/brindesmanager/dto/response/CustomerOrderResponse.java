package br.com.rafael.brindesmanager.dto.response;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record CustomerOrderResponse(
        Long id,
        String code,
        Long customerId,
        String customerName,
        String customerCompanyName,
        Long userId,
        String status,
        String origin,
        boolean unread,
        BigDecimal totalAmount,
        String notes,
        String customerMessage,
        Boolean active,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<OrderItemResponse> items
) {
}
