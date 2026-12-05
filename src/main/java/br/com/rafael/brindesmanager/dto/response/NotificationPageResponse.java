package br.com.rafael.brindesmanager.dto.response;

import java.util.List;

public record NotificationPageResponse(
        List<NotificationItemResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        long unreadCount
) {
}
