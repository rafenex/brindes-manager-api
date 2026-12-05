package br.com.rafael.brindesmanager.dto.response;

public record NotificationMarkAllReadResponse(
        int markedCount,
        long unreadCount
) {
}
