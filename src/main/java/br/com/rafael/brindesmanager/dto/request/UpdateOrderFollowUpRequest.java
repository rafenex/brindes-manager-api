package br.com.rafael.brindesmanager.dto.request;

import java.time.LocalDate;

public record UpdateOrderFollowUpRequest(
        Boolean markAsSent,
        LocalDate followUpDate
) {
}
