package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.dto.response.NotificationItemResponse;
import br.com.rafael.brindesmanager.entity.NotificationCategory;
import br.com.rafael.brindesmanager.entity.NotificationSeverity;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class NotificationRepository {
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public record NewNotification(
            long companyId,
            NotificationCategory category,
            NotificationSeverity severity,
            String title,
            String message,
            String resourceType,
            Long resourceId,
            String actionRoute,
            boolean adminOnlyAction,
            String dedupKey,
            Map<String, Object> metadata
    ) {
    }

    public boolean existsByDedupKey(long companyId, String dedupKey, Duration window) {
        if (dedupKey == null || dedupKey.isBlank()) {
            return false;
        }
        if (window == null) {
            return Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(
                        select 1 from notifications
                        where company_id = ? and dedup_key = ?
                    )
                    """, Boolean.class, companyId, dedupKey));
        }
        OffsetDateTime cutoff = OffsetDateTime.now().minus(window);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(
                    select 1 from notifications
                    where company_id = ? and dedup_key = ? and created_at >= ?
                )
                """, Boolean.class, companyId, dedupKey, cutoff));
    }

    public Long insert(NewNotification notification) {
        String metadataJson = serializeMetadata(notification.metadata());
        return jdbc.queryForObject("""
                insert into notifications (
                    company_id, category, severity, title, message,
                    resource_type, resource_id, action_route, admin_only_action,
                    dedup_key, metadata
                )
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                returning id
                """,
                Long.class,
                notification.companyId(),
                notification.category().name(),
                notification.severity().name(),
                notification.title(),
                notification.message(),
                notification.resourceType(),
                notification.resourceId(),
                notification.actionRoute(),
                notification.adminOnlyAction(),
                notification.dedupKey(),
                metadataJson
        );
    }

    public long countUnread(long companyId, long userId) {
        Long count = jdbc.queryForObject("""
                select count(*)
                from notifications n
                left join notification_reads nr
                  on nr.notification_id = n.id and nr.user_id = ?
                where n.company_id = ? and nr.notification_id is null
                """, Long.class, userId, companyId);
        return count == null ? 0L : count;
    }

    public long countFiltered(long companyId, long userId, NotificationCategory category, boolean unreadOnly) {
        StringBuilder sql = new StringBuilder("""
                select count(*)
                from notifications n
                left join notification_reads nr
                  on nr.notification_id = n.id and nr.user_id = ?
                where n.company_id = ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(userId);
        params.add(companyId);
        if (category != null) {
            sql.append(" and n.category = ?");
            params.add(category.name());
        }
        if (unreadOnly) {
            sql.append(" and nr.notification_id is null");
        }
        Long count = jdbc.queryForObject(sql.toString(), Long.class, params.toArray());
        return count == null ? 0L : count;
    }

    public List<NotificationItemResponse> list(
            long companyId,
            long userId,
            NotificationCategory category,
            boolean unreadOnly,
            int page,
            int size
    ) {
        StringBuilder sql = new StringBuilder("""
                select n.id, n.category, n.severity, n.title, n.message,
                       n.resource_type, n.resource_id, n.action_route, n.admin_only_action,
                       n.created_at, n.metadata, nr.read_at
                from notifications n
                left join notification_reads nr
                  on nr.notification_id = n.id and nr.user_id = ?
                where n.company_id = ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(userId);
        params.add(companyId);
        if (category != null) {
            sql.append(" and n.category = ?");
            params.add(category.name());
        }
        if (unreadOnly) {
            sql.append(" and nr.notification_id is null");
        }
        sql.append(" order by n.created_at desc, n.id desc limit ? offset ?");
        params.add(size);
        params.add((long) page * size);
        return jdbc.query(sql.toString(), (rs, rowNum) -> mapRow(rs), params.toArray());
    }

    public boolean existsForCompany(long companyId, long notificationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(
                    select 1 from notifications where id = ? and company_id = ?
                )
                """, Boolean.class, notificationId, companyId));
    }

    public OffsetDateTime markRead(long notificationId, long userId) {
        jdbc.update("""
                insert into notification_reads (notification_id, user_id, read_at)
                values (?, ?, now())
                on conflict (notification_id, user_id) do nothing
                """, notificationId, userId);
        return jdbc.queryForObject("""
                select read_at from notification_reads where notification_id = ? and user_id = ?
                """, OffsetDateTime.class, notificationId, userId);
    }

    public void markUnread(long notificationId, long userId) {
        jdbc.update("""
                delete from notification_reads where notification_id = ? and user_id = ?
                """, notificationId, userId);
    }

    public int markAllRead(long companyId, long userId, NotificationCategory category) {
        if (category == null) {
            return jdbc.update("""
                    insert into notification_reads (notification_id, user_id, read_at)
                    select n.id, ?, now()
                    from notifications n
                    where n.company_id = ?
                      and not exists (
                          select 1 from notification_reads nr
                          where nr.notification_id = n.id and nr.user_id = ?
                      )
                    on conflict (notification_id, user_id) do nothing
                    """, userId, companyId, userId);
        }
        return jdbc.update("""
                insert into notification_reads (notification_id, user_id, read_at)
                select n.id, ?, now()
                from notifications n
                where n.company_id = ?
                  and n.category = ?
                  and not exists (
                      select 1 from notification_reads nr
                      where nr.notification_id = n.id and nr.user_id = ?
                  )
                on conflict (notification_id, user_id) do nothing
                """, userId, companyId, category.name(), userId);
    }

    private NotificationItemResponse mapRow(ResultSet rs) throws SQLException {
        OffsetDateTime readAt = rs.getObject("read_at", OffsetDateTime.class);
        Long resourceId = rs.getObject("resource_id") == null ? null : rs.getLong("resource_id");
        return new NotificationItemResponse(
                rs.getLong("id"),
                NotificationCategory.valueOf(rs.getString("category")),
                NotificationSeverity.valueOf(rs.getString("severity")),
                rs.getString("title"),
                rs.getString("message"),
                rs.getString("resource_type"),
                resourceId,
                rs.getString("action_route"),
                rs.getBoolean("admin_only_action"),
                readAt != null,
                readAt,
                rs.getObject("created_at", OffsetDateTime.class),
                deserializeMetadata(rs.getString("metadata"))
        );
    }

    private String serializeMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (Exception exception) {
            return "{}";
        }
    }

    private Map<String, Object> deserializeMetadata(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Collections.emptyMap() : parsed;
        } catch (Exception exception) {
            return Collections.emptyMap();
        }
    }
}
