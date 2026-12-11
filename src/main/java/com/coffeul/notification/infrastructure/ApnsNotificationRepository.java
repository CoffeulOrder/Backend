package com.coffeul.notification.infrastructure;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@Repository
public class ApnsNotificationRepository {
    private final JdbcTemplate jdbc;

    public ApnsNotificationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void register(long memberId, String token, String environment) {
        jdbc.update("""
                INSERT INTO apns_device (member_id, token, environment, registered_at)
                VALUES (?, ?, ?, UTC_TIMESTAMP(6)) AS incoming
                ON DUPLICATE KEY UPDATE member_id = incoming.member_id, registered_at = incoming.registered_at, active = TRUE
                """, memberId, token, environment);
    }

    public void unregister(long memberId, String token, String environment) {
        jdbc.update("UPDATE apns_device SET active = FALSE WHERE member_id = ? AND token = ? AND environment = ?",
                memberId, token, environment);
    }

    public void enqueueReady(long orderId, long memberId, String environment) {
        jdbc.update("""
                INSERT INTO apns_ready_notification (order_id, device_id, available_at, expires_at)
                SELECT ?, id, UTC_TIMESTAMP(6), TIMESTAMPADD(MINUTE, 15, UTC_TIMESTAMP(6)) FROM apns_device
                WHERE member_id = ? AND active = TRUE AND environment = ?
                ON DUPLICATE KEY UPDATE state = apns_ready_notification.state
                """, orderId, memberId, environment);
    }

    public List<Long> dueIds() {
        return jdbc.queryForList("""
                SELECT id FROM apns_ready_notification WHERE state = 'QUEUED' AND available_at <= UTC_TIMESTAMP(6)
                ORDER BY available_at, id LIMIT 20
                """, Long.class);
    }

    public boolean claim(long id) {
        return jdbc.update("""
                UPDATE apns_ready_notification SET attempts = attempts + 1,
                    available_at = TIMESTAMPADD(SECOND, 40, UTC_TIMESTAMP(6))
                WHERE id = ? AND state = 'QUEUED' AND available_at <= UTC_TIMESTAMP(6)
                """, id) == 1;
    }

    public Optional<Destination> destination(long id) {
        return jdbc.query("""
                SELECT n.id, n.order_id, n.device_id, n.attempts, n.expires_at,
                    d.environment, d.token, d.registered_at
                FROM apns_ready_notification n
                JOIN orders o ON o.id = n.order_id AND o.status = 'READY'
                JOIN apns_device d ON d.id = n.device_id AND d.active = TRUE AND d.member_id = o.member_id
                JOIN member m ON m.id = d.member_id AND m.status = 'ACTIVE'
                WHERE n.id = ? AND n.state = 'QUEUED' AND n.expires_at > UTC_TIMESTAMP(6)
                """, (rs, row) -> new Destination(rs.getLong("id"), rs.getLong("order_id"), rs.getLong("device_id"),
                rs.getInt("attempts"), rs.getString("environment"), rs.getString("token"),
                rs.getObject("registered_at", LocalDateTime.class),
                rs.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)), id).stream().findFirst();
    }

    public void finish(long id, int attempt, boolean sent) {
        jdbc.update("UPDATE apns_ready_notification SET state = ? WHERE id = ? AND attempts = ? AND state = 'QUEUED'",
                sent ? "SENT" : "DROPPED", id, attempt);
    }

    public void dropUnavailable(long id) {
        jdbc.update("UPDATE apns_ready_notification SET state = 'DROPPED' WHERE id = ? AND state = 'QUEUED'", id);
    }

    public void deactivateUnregistered(Destination destination) {
        jdbc.update("UPDATE apns_device SET active = FALSE WHERE id = ? AND registered_at = ?",
                destination.deviceId(), destination.registeredAt());
    }

    public record Destination(long id, long orderId, long deviceId, int attempt, String environment, String token,
                              LocalDateTime registeredAt, Instant expiresAt) { }
}
