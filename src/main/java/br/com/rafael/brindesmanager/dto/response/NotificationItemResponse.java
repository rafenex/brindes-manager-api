package br.com.rafael.brindesmanager.dto.response;

import br.com.rafael.brindesmanager.entity.NotificationCategory;
import br.com.rafael.brindesmanager.entity.NotificationSeverity;

import java.time.OffsetDateTime;
import java.util.Map;

public record NotificationItemResponse(
        long id,
        NotificationCategory category,
        NotificationSeverity severity,
        String title,
        String message,
        String resourceType,
        Long resourceId,
        String actionRoute,
        boolean adminOnlyAction,
        boolean read,
        OffsetDateTime readAt,
        OffsetDateTime createdAt,
        Map<String, Object> metadata
) {
}
