package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.response.NotificationMarkAllReadResponse;
import br.com.rafael.brindesmanager.dto.response.NotificationPageResponse;
import br.com.rafael.brindesmanager.dto.response.NotificationReadResponse;
import br.com.rafael.brindesmanager.dto.response.NotificationUnreadCountResponse;
import br.com.rafael.brindesmanager.entity.NotificationCategory;
import br.com.rafael.brindesmanager.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    @GetMapping("/unread-count")
    public NotificationUnreadCountResponse unreadCount() {
        return notificationService.unreadCount();
    }

    @GetMapping
    public NotificationPageResponse list(
            @RequestParam(required = false) NotificationCategory category,
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return notificationService.list(category, unreadOnly, page, size);
    }

    @PatchMapping("/{id}/read")
    public NotificationReadResponse markRead(@PathVariable long id) {
        return notificationService.markRead(id);
    }

    @PatchMapping("/{id}/unread")
    public NotificationReadResponse markUnread(@PathVariable long id) {
        return notificationService.markUnread(id);
    }

    @PatchMapping("/read-all")
    public NotificationMarkAllReadResponse markAllRead(
            @RequestParam(required = false) NotificationCategory category
    ) {
        return notificationService.markAllRead(category);
    }
}
