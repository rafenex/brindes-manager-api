package br.com.rafael.brindesmanager.dto.response;

import java.time.OffsetDateTime;

public record NotificationReadResponse(
        long id,
        boolean read,
        OffsetDateTime readAt,
        long unreadCount
) {
}
