package br.com.rafael.brindesmanager.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record OrderFollowUpSummaryResponse(
        List<Item> overdue,
        List<Item> today,
        int overdueCount,
        int todayCount
) {
    public record Item(
            Long orderId,
            String orderCode,
            String status,
            Long customerId,
            String customerName,
            String customerCompanyName,
            String customerPhone,
            BigDecimal totalAmount,
            LocalDateTime sentAt,
            LocalDate followUpDate,
            boolean overdue
    ) {
    }
}
