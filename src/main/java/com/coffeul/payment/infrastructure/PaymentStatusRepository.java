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

    @Override
    public Optional<ReceiptApproval> findApprovedForReceipt(long orderId) {
        return jdbc.query("""
                SELECT amount, method, easy_pay_provider, card_bin, card_last_four, installment_months, approval_number,
                    approved_at
                FROM payment WHERE approved_order_id = ? AND approved_at IS NOT NULL
                """, (rs, row) -> new ReceiptApproval(rs.getInt("amount"), rs.getString("method"),
                rs.getString("easy_pay_provider"), maskedCardNumber(rs.getString("card_bin"), rs.getString("card_last_four")),
                rs.getObject("installment_months", Integer.class), rs.getString("approval_number"),
                instant(rs, "approved_at")), orderId).stream().findFirst();
    }

    /**
     * 저장된 BIN·끝 네 자리 중 있는 값만 드러낸다.
     * 둘 다 있으면 앞 4 + 끝 4, 끝만 있으면 끝 4, BIN만 있으면 앞 6자리까지 보여 준다.
     */
    static String maskedCardNumber(String bin, String lastFour) {
        boolean hasBin = bin != null && bin.matches("[0-9]{6,8}");
        boolean hasLastFour = lastFour != null && lastFour.matches("[0-9]{4}");
        if (hasBin && hasLastFour) return bin.substring(0, 4) + " **** **** " + lastFour;
        if (hasLastFour) return "**** **** **** " + lastFour;
        if (hasBin) return bin.substring(0, 4) + " " + bin.substring(4, 6) + "** **** ****";
        return null;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime time = rs.getObject(column, LocalDateTime.class);
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }
}
