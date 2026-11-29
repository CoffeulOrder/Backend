package com.coffeul.payment.infrastructure;

import com.coffeul.payment.api.PaymentStatusApi;
import com.coffeul.payment.api.PaymentCancellationApi;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

@Repository
public class PaymentStatusRepository implements PaymentStatusApi {
    private final JdbcTemplate jdbc;
    private final PaymentCancellationApi cancellations;

    public PaymentStatusRepository(JdbcTemplate jdbc, PaymentCancellationApi cancellations) {
        this.jdbc = jdbc;
        this.cancellations = cancellations;
    }

    @Override
    public Optional<Snapshot> findLatest(long orderId) {
        return jdbc.query("""
                SELECT attempt_no, pg_provider, pg_order_id, status, amount, method, approved_at, canceled_at
                FROM payment WHERE order_id = ? ORDER BY attempt_no DESC LIMIT 1
                """, (rs, row) -> new Snapshot(rs.getInt("attempt_no"), rs.getString("pg_provider"),
                rs.getString("pg_order_id"), rs.getString("status"), rs.getInt("amount"), rs.getString("method"),
                instant(rs, "approved_at"), instant(rs, "canceled_at"), null), orderId).stream().findFirst()
                .map(payment -> {
                    var summary = cancellations.findSummary(orderId).orElse(null);
                    Refund refund = summary == null ? null : new Refund(summary.status(), summary.amount(),
                            summary.succeededAt(), summary.refundedAmount(), summary.pendingAmount(),
                            summary.remainingAmount(), summary.hasFailedRefund(), summary.reason(), summary.customerMemo());
                    return new Snapshot(payment.attemptNo(), payment.pgProvider(), payment.pgOrderId(), payment.status(),
                            payment.amount(), payment.method(), payment.approvedAt(), payment.canceledAt(), refund);
                });
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime time = rs.getObject(column, LocalDateTime.class);
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }
}
