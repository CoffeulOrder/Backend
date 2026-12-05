package com.coffeul.payment.infrastructure;

import com.coffeul.payment.api.PaymentCancellationApi.Cancellation;
import com.coffeul.payment.api.PaymentCancellationApi.RefundSummary;
import com.coffeul.payment.api.RefundOrderStatePort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PaymentCancellationRepository {
    public record Payment(long id, long orderId, String provider, String paymentId, String transactionId,
                          String storeId, String channelKey, int amount, String status, boolean appReview,
                          String method) {
        /** 심사 결제이면서 승인 수단이 로컬 표시값일 때만 실제 PG 출금이 없었던 것으로 본다. */
        public boolean locallyApproved() {
            return appReview && "APP_REVIEW".equals(method);
        }
    }
    public record CancellationRequest(Cancellation cancellation, String requestedByType, String reason) { }
    public record StaffRequest(Cancellation cancellation, Long staffId, String reason, String customerMemo) { }
    public record Claim(long id, Payment payment, int amount, String idempotencyKey, int attempt,
                        String requestedByType, String reason, String requestType, Integer expectedCancellableAmount) {
        public Claim(long id, Payment payment, int amount, String idempotencyKey, int attempt,
                     String requestedByType, String reason) {
            this(id, payment, amount, idempotencyKey, attempt, requestedByType, reason, "ORDER_CANCEL", null);
        }
    }

    private final JdbcTemplate jdbc;
    private final RefundOrderStatePort orderState;

    public PaymentCancellationRepository(JdbcTemplate jdbc, RefundOrderStatePort orderState) {
        this.jdbc = jdbc;
        this.orderState = orderState;
    }

    public Optional<Payment> lockPayment(long orderId) {
        return jdbc.query("SELECT * FROM payment WHERE order_id = ? AND status IN ('APPROVED', 'CANCELED') FOR UPDATE",
                (rs, row) -> payment(rs), orderId).stream().findFirst();
    }

    public Optional<Payment> findPayment(long orderId) {
        return jdbc.query("SELECT * FROM payment WHERE order_id = ? AND status IN ('APPROVED', 'CANCELED')",
                (rs, row) -> payment(rs), orderId).stream().findFirst();
    }

    public Instant approvedAt(long paymentId) {
        List<Instant> times = jdbc.query("SELECT approved_at FROM payment WHERE id = ?",
                (rs, row) -> instant(rs, "approved_at"), paymentId);
        return times.isEmpty() ? null : times.get(0);
    }

    public Optional<Cancellation> findByOrderId(long orderId) {
        return findSummary(orderId).map(summary -> new Cancellation(summary.refundId(), summary.status(), summary.amount()));
    }

    public Optional<RefundSummary> findSummary(long orderId) {
        return jdbc.query("""
                SELECT c.id, c.status, c.cancel_amount, c.cancel_reason, c.customer_memo, c.succeeded_at, p.amount,
                    (SELECT COALESCE(SUM(r.cancel_amount), 0) FROM payment_cancel r
                        WHERE r.payment_id = p.id AND r.status = 'SUCCEEDED') AS refunded_amount,
                    (SELECT COALESCE(SUM(r.cancel_amount), 0) FROM payment_cancel r
                        WHERE r.payment_id = p.id AND r.status = 'REQUESTED') AS pending_amount,
                    EXISTS(SELECT 1 FROM payment_cancel r WHERE r.payment_id = p.id AND r.status = 'FAILED') AS has_failed
                FROM payment_cancel c JOIN payment p ON p.id = c.payment_id
                WHERE p.order_id = ? ORDER BY c.id DESC LIMIT 1
                """, (rs, row) -> new RefundSummary(rs.getLong("id"), rs.getString("status"), rs.getInt("cancel_amount"),
                rs.getInt("refunded_amount"), rs.getInt("pending_amount"),
                rs.getInt("amount") - rs.getInt("refunded_amount") - rs.getInt("pending_amount"),
                rs.getBoolean("has_failed"), rs.getString("cancel_reason"), rs.getString("customer_memo"),
                instant(rs, "succeeded_at")), orderId).stream().findFirst();
    }

    /** 기존 전액 주문 취소 요청은 신규 직원 환불 행과 섞지 않는다. */
    public Optional<CancellationRequest> findRequestByOrderId(long orderId) {
        return jdbc.query("""
                SELECT c.id, c.status, c.cancel_amount, c.requested_by_type, c.cancel_reason FROM payment_cancel c
                JOIN payment p ON p.id = c.payment_id
                WHERE p.order_id = ? AND c.request_type = 'ORDER_CANCEL' ORDER BY c.id LIMIT 1
                """, (rs, row) -> new CancellationRequest(new Cancellation(rs.getLong("id"), rs.getString("status"),
                rs.getInt("cancel_amount")), rs.getString("requested_by_type"), rs.getString("cancel_reason")),
                orderId).stream().findFirst();
    }

    public Optional<StaffRequest> findStaffRequest(long paymentId, String clientKey) {
        return jdbc.query("""
                SELECT id, status, cancel_amount, requested_by_id, cancel_reason, customer_memo FROM payment_cancel
                WHERE payment_id = ? AND client_idempotency_key = ? AND request_type = 'STAFF_REFUND'
                """, (rs, row) -> new StaffRequest(new Cancellation(rs.getLong("id"), rs.getString("status"),
                rs.getInt("cancel_amount")), rs.getLong("requested_by_id"), rs.getString("cancel_reason"),
                rs.getString("customer_memo")), paymentId, clientKey).stream().findFirst();
    }

    public Cancellation insert(Payment payment, String actor, String reason) {
        jdbc.update("""
                INSERT INTO payment_cancel (payment_id, cancel_amount, cancel_reason, requested_by_type,
                    status, idempotency_key) VALUES (?, ?, ?, ?, 'REQUESTED', ?)
                """, payment.id(), payment.amount(), reason, actor, UUID.randomUUID().toString());
        return findRequestByOrderId(payment.orderId()).orElseThrow().cancellation();
    }

    public StaffRequest insertStaffRefund(Payment payment, Long staffId, int amount, String reason, String memo,
                                         String clientKey, int policyHours, int expectedCancellableAmount) {
        jdbc.update("""
                INSERT INTO payment_cancel (payment_id, cancel_amount, cancel_reason, requested_by_type,
                    status, idempotency_key, request_type, client_idempotency_key, requested_by_id,
                    customer_memo, policy_hours_snapshot, pg_remaining_amount)
                VALUES (?, ?, ?, 'STAFF', 'REQUESTED', ?, 'STAFF_REFUND', ?, ?, ?, ?, ?)
                """, payment.id(), amount, reason, UUID.randomUUID().toString(), clientKey, staffId, memo,
                policyHours, expectedCancellableAmount);
        return findStaffRequest(payment.id(), clientKey).orElseThrow();
    }

    public List<Long> dueIds(String provider, Instant now, int limit) {
        return jdbc.query("""
                SELECT c.id FROM payment_cancel c JOIN payment p ON p.id = c.payment_id
                JOIN orders o ON o.id = p.order_id
                WHERE c.status = 'REQUESTED' AND (c.next_retry_at IS NULL OR c.next_retry_at <= ?)
                    AND p.pg_provider = ? AND p.status IN ('APPROVED', 'CANCELED')
                    AND ((c.request_type = 'STAFF_REFUND' AND c.requested_by_type = 'STAFF'
                        AND o.status IN ('COMPLETED', 'UNCLAIMED', 'PARTIALLY_REFUNDED'))
                    OR (c.request_type = 'ORDER_CANCEL'
                        AND ((o.status = 'CANCELED' AND c.requested_by_type = 'CUSTOMER')
                            OR (o.status = 'REJECTED' AND c.requested_by_type = 'STAFF')
                            OR (o.status IN ('EXPIRED', 'REJECTED', 'AUTO_CANCELED') AND c.requested_by_type = 'SYSTEM'))))
                ORDER BY c.id LIMIT ?
                """, (rs, row) -> rs.getLong(1), utc(now), provider, limit);
    }

    public Optional<Claim> claim(long id, String provider, Instant now, Instant leaseUntil) {
        List<Long> orderIds = jdbc.query("""
                SELECT p.order_id FROM payment_cancel c JOIN payment p ON p.id = c.payment_id WHERE c.id = ?
                """, (rs, row) -> rs.getLong(1), id);
        if (orderIds.isEmpty()) return Optional.empty();
        orderState.lockForRefund(orderIds.get(0));
        if (lockPayment(orderIds.get(0)).isEmpty()) return Optional.empty();
        int updated = jdbc.update("""
                UPDATE payment_cancel c JOIN payment p ON p.id = c.payment_id
                JOIN orders o ON o.id = p.order_id
                SET c.attempt_count = c.attempt_count + 1, c.next_retry_at = ?
                WHERE c.id = ? AND c.status = 'REQUESTED'
                    AND (c.next_retry_at IS NULL OR c.next_retry_at <= ?)
                    AND p.pg_provider = ? AND p.status IN ('APPROVED', 'CANCELED')
                    AND ((c.request_type = 'STAFF_REFUND' AND c.requested_by_type = 'STAFF'
                        AND o.status IN ('COMPLETED', 'UNCLAIMED', 'PARTIALLY_REFUNDED'))
                    OR (c.request_type = 'ORDER_CANCEL'
                        AND ((o.status = 'CANCELED' AND c.requested_by_type = 'CUSTOMER')
                            OR (o.status = 'REJECTED' AND c.requested_by_type = 'STAFF')
                            OR (o.status IN ('EXPIRED', 'REJECTED', 'AUTO_CANCELED') AND c.requested_by_type = 'SYSTEM'))))
                """, utc(leaseUntil), id, utc(now), provider);
        if (updated == 0) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT c.id AS cancel_id, c.cancel_amount, c.idempotency_key, c.attempt_count,
                    c.requested_by_type, c.cancel_reason, c.request_type, c.pg_remaining_amount, p.*
                FROM payment_cancel c JOIN payment p ON p.id = c.payment_id WHERE c.id = ?
                """, (rs, row) -> new Claim(rs.getLong("cancel_id"), payment(rs), rs.getInt("cancel_amount"),
                rs.getString("idempotency_key"), rs.getInt("attempt_count"), rs.getString("requested_by_type"),
                rs.getString("cancel_reason"), rs.getString("request_type"),
                rs.getObject("pg_remaining_amount", Integer.class)), id).stream().findFirst();
    }

    public void succeed(Claim claim, Instant now) {
        // 모든 주문 요청과 같은 주문 → 결제 → 환불 순서로 잠근다.
        orderState.lockForRefund(claim.payment().orderId());
        Payment payment = lockPayment(claim.payment().orderId()).orElseThrow();
        if (payment.id() != claim.payment().id()) {
            throw new IllegalStateException("CANCEL_PAYMENT_CHANGED");
        }
        int updated = jdbc.update("""
                UPDATE payment_cancel SET status = 'SUCCEEDED', succeeded_at = ?, next_retry_at = NULL,
                    last_error_code = NULL, last_error_message = NULL
                WHERE id = ? AND status = 'REQUESTED' AND attempt_count = ?
                """, utc(now), claim.id(), claim.attempt());
        if (updated == 0) {
            return;
        }
        int refunded = jdbc.queryForObject("""
                SELECT COALESCE(SUM(cancel_amount), 0) FROM payment_cancel WHERE payment_id = ? AND status = 'SUCCEEDED'
                """, Integer.class, payment.id());
        if (refunded > payment.amount()) {
            throw new IllegalStateException("CANCEL_TOTAL_EXCEEDED");
        }
        if (refunded == payment.amount() && "APPROVED".equals(payment.status())) {
            if (jdbc.update("""
                    UPDATE payment SET status = 'CANCELED', canceled_at = ?, version = version + 1
                    WHERE id = ? AND status = 'APPROVED'
                    """, utc(now), payment.id()) != 1) {
                throw new IllegalStateException("CANCEL_PAYMENT_CHANGED");
            }
        }
        if ("STAFF_REFUND".equals(claim.requestType())) {
            Long staffId = jdbc.queryForObject("SELECT requested_by_id FROM payment_cancel WHERE id = ?", Long.class, claim.id());
            orderState.staffRefundSucceeded(payment.orderId(), staffId, refunded, payment.amount(), claim.reason(), now);
        }
    }

    public void retry(Claim claim, Instant retryAt, String safeCode) {
        jdbc.update("""
                UPDATE payment_cancel SET next_retry_at = ?, last_error_code = ?, last_error_message = NULL
                WHERE id = ? AND status = 'REQUESTED' AND attempt_count = ?
                """, utc(retryAt), safeCode, claim.id(), claim.attempt());
    }

    public void fail(Claim claim, String safeCode) {
        jdbc.update("""
                UPDATE payment_cancel SET status = 'FAILED', next_retry_at = NULL,
                    last_error_code = ?, last_error_message = NULL
                WHERE id = ? AND status = 'REQUESTED' AND attempt_count = ?
                """, safeCode, claim.id(), claim.attempt());
    }

    private static Payment payment(ResultSet rs) throws SQLException {
        return new Payment(rs.getLong("id"), rs.getLong("order_id"), rs.getString("pg_provider"),
                rs.getString("pg_order_id"), rs.getString("payment_key"), rs.getString("portone_store_id"),
                rs.getString("portone_channel_key"), rs.getInt("amount"), rs.getString("status"),
                rs.getBoolean("app_review"), rs.getString("method"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
