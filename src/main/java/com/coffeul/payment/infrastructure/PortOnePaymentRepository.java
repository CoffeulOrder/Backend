package com.coffeul.payment.infrastructure;

import com.coffeul.payment.api.PortOneMerchantConfigPort;
import com.coffeul.payment.api.PortOnePaymentApi.Approval;
import com.coffeul.payment.api.PortOnePaymentApi.Attempt;
import com.coffeul.payment.api.PortOnePaymentApi.RetryAttempt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PortOnePaymentRepository {
    public static final String PROVIDER = "INICIS_V2";
    private static final String SELECT_ATTEMPT = """
            SELECT id, order_id, pg_order_id, status, amount, portone_store_id, portone_channel_key, method, approved_at,
                app_review
            FROM payment WHERE pg_order_id = ? AND pg_provider = ?
            """;
    private static final RowMapper<Attempt> ATTEMPT_ROW = (rs, row) -> {
        var approvedAt = rs.getObject("approved_at", LocalDateTime.class);
        return new Attempt(rs.getLong("id"), rs.getLong("order_id"), rs.getString("pg_order_id"),
                rs.getString("status"), rs.getInt("amount"), rs.getString("portone_store_id"),
                rs.getString("portone_channel_key"), rs.getString("method"),
                approvedAt == null ? null : approvedAt.toInstant(ZoneOffset.UTC), rs.getBoolean("app_review"));
    };

    private final JdbcTemplate jdbc;

    public PortOnePaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void prepare(Long orderId, Long storeId, PortOneMerchantConfigPort.Config config,
                        String paymentId, int amount) {
        jdbc.update("""
                INSERT INTO payment (order_id, store_id, merchant_pg_id, pg_provider, attempt_no,
                    pg_order_id, amount, status, confirm_idempotency_key, portone_store_id, portone_channel_key, app_review)
                VALUES (?, ?, ?, ?, 1, ?, ?, 'READY', ?, ?, ?, ?)
                """, orderId, storeId, config.merchantPgId(), PROVIDER, paymentId, amount,
                UUID.randomUUID().toString(), config.portOneStoreId(), config.channelKey(), config.appReview());
    }

    public Optional<Attempt> find(Long orderId, String paymentId) {
        return find(orderId, paymentId, false);
    }

    public Optional<Attempt> findByPaymentId(String paymentId) {
        return jdbc.query(SELECT_ATTEMPT, ATTEMPT_ROW, paymentId, PROVIDER).stream()
                .filter(attempt -> paymentId.equals(attempt.paymentId())).findFirst();
    }

    public Optional<Attempt> findForUpdate(Long orderId, String paymentId) {
        return find(orderId, paymentId, true);
    }

    public Optional<RetryAttempt> findCurrent(long orderId, boolean lock) {
        return jdbc.query("""
                SELECT id, order_id, pg_order_id, status, amount, portone_store_id, portone_channel_key,
                    method, approved_at, attempt_no, app_review FROM payment
                WHERE order_id = ? AND pg_provider = ? ORDER BY attempt_no DESC LIMIT 1
                """ + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> new RetryAttempt(ATTEMPT_ROW.mapRow(rs, row), rs.getInt("attempt_no")),
                orderId, PROVIDER).stream().findFirst();
    }

    public int resumeFailed(long id) {
        return jdbc.update("""
                UPDATE payment SET status = 'READY', failure_code = NULL, failure_message = NULL,
                    failed_at = NULL, payment_key = NULL, approved_at = NULL, method = NULL,
                    card_last_four = NULL, installment_months = NULL, approval_number = NULL, easy_pay_provider = NULL,
                    card_bin = NULL, card_issuer = NULL,
                    version = version + 1
                WHERE id = ? AND status IN ('UNKNOWN','FAILED')
                """, id);
    }

    private Optional<Attempt> find(Long orderId, String paymentId, boolean lock) {
        String sql = SELECT_ATTEMPT + "AND order_id = ?" + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, ATTEMPT_ROW, paymentId, PROVIDER, orderId).stream()
                .filter(attempt -> paymentId.equals(attempt.paymentId())).findFirst();
    }

    public int approve(long id, Approval approval) {
        var receipt = approval.receiptMetadata();
        return jdbc.update("""
                UPDATE payment SET status = 'APPROVED', payment_key = ?, method = ?, approved_at = ?,
                    card_last_four = ?, installment_months = ?, approval_number = ?, easy_pay_provider = ?,
                    card_bin = ?, card_issuer = ?
                WHERE id = ? AND status IN ('READY', 'UNKNOWN')
                """, approval.transactionId(), approval.method(), LocalDateTime.ofInstant(approval.paidAt(), ZoneOffset.UTC),
                receipt.cardLastFour(), receipt.installmentMonths(), receipt.approvalNumber(), receipt.easyPayProvider(),
                receipt.cardBin(), receipt.cardIssuer(), id);
    }
}
