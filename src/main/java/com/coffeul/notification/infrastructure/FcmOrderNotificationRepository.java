package com.coffeul.notification.infrastructure;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class FcmOrderNotificationRepository {
    private final JdbcTemplate jdbc;

    public FcmOrderNotificationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(long orderId, long memberId, Kind kind, String reason, Integer amount) {
        int lifetimeMinutes = kind == Kind.READY ? 15 : 24 * 60;
        jdbc.update("""
                INSERT INTO fcm_order_notification (order_id, device_id, kind, reason, amount, available_at, expires_at)
                SELECT ?, id, ?, ?, ?, UTC_TIMESTAMP(6), TIMESTAMPADD(MINUTE, ?, UTC_TIMESTAMP(6))
                FROM fcm_device WHERE member_id = ? AND active = TRUE
                ON DUPLICATE KEY UPDATE state = fcm_order_notification.state
                """, orderId, kind.name(), reason, amount, lifetimeMinutes, memberId);
    }

    public List<Long> dueIds() {
        return jdbc.queryForList("""
                SELECT id FROM fcm_order_notification
                WHERE state = 'QUEUED' AND available_at <= UTC_TIMESTAMP(6)
                ORDER BY available_at, id LIMIT 20
                """, Long.class);
    }

    public Optional<Job> lockDue(long id) {
        return jdbc.query("""
                SELECT id, order_id, device_id, kind, reason, amount, attempts, expires_at
                FROM fcm_order_notification
                WHERE id = ? AND state = 'QUEUED' AND available_at <= UTC_TIMESTAMP(6)
                FOR UPDATE SKIP LOCKED
                """, (rs, row) -> new Job(rs.getLong("id"), rs.getLong("order_id"), rs.getLong("device_id"),
                Kind.valueOf(rs.getString("kind")), rs.getString("reason"), rs.getObject("amount", Integer.class),
                rs.getInt("attempts"), rs.getObject("expires_at", LocalDateTime.class)), id).stream().findFirst();
    }

    public Optional<Destination> lockDestination(Job job) {
        return jdbc.query("""
                SELECT d.token, d.member_id, d.session_family_id, o.status, o.pickup_no, o.ready_at, o.cleanup_available_at,
                       s.name AS store_name, UTC_TIMESTAMP(6) AS server_time
                FROM fcm_device d
                JOIN member m ON m.id = d.member_id AND m.status = 'ACTIVE'
                JOIN orders o ON o.id = ? AND o.member_id = d.member_id
                JOIN store s ON s.id = o.store_id
                WHERE d.id = ? AND d.active = TRUE
                FOR UPDATE OF d
                """, (rs, row) -> new Destination(rs.getString("token"), rs.getLong("member_id"),
                rs.getString("session_family_id"), rs.getString("status"),
                rs.getObject("pickup_no", Integer.class), rs.getString("store_name"),
                rs.getObject("ready_at", LocalDateTime.class), rs.getObject("cleanup_available_at", LocalDateTime.class),
                rs.getObject("server_time", LocalDateTime.class)),
                job.orderId(), job.deviceId()).stream().findFirst();
    }

    public void deactivateDevice(long deviceId) {
        jdbc.update("UPDATE fcm_device SET active = FALSE WHERE id = ?", deviceId);
    }

    public void finish(long id, boolean sent) {
        jdbc.update("UPDATE fcm_order_notification SET state = ?, attempts = attempts + 1 WHERE id = ?",
                sent ? "SENT" : "DROPPED", id);
    }

    public void defer(Job job) {
        int retryDelaySeconds = 60 * (1 << job.attempts());
        jdbc.update("""
                UPDATE fcm_order_notification
                SET attempts = attempts + 1, available_at = TIMESTAMPADD(SECOND, ?, UTC_TIMESTAMP(6))
                WHERE id = ?
                """, retryDelaySeconds, job.id());
    }

    public enum Kind { READY, REJECTED, REFUNDED }

    public record Job(long id, long orderId, long deviceId, Kind kind, String reason, Integer amount,
                      int attempts, LocalDateTime expiresAt) { }

    public record Destination(String token, long memberId, String sessionFamilyId, String orderStatus,
                              Integer pickupNumber, String storeName,
                              LocalDateTime readyAt, LocalDateTime pickupDeadline, LocalDateTime serverTime) { }
}
