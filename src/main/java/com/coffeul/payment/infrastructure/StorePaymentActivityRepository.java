package com.coffeul.payment.infrastructure;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/** 매장별 결제 승인과 성공 환불의 일별 집계. 운영 매출에 포함할 범위는 호출 계약에서 정한다. */
@Repository
public class StorePaymentActivityRepository {
    private final JdbcTemplate jdbc;

    public StorePaymentActivityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record DailyActivity(LocalDate day, String provider, boolean orderPlaced,
                                long approvedPaymentCount, long approvedAmount,
                                long successfulRefundCount, long refundedAmount) {
    }

    /** @throws IllegalArgumentException 시작일이 종료일과 같거나 뒤인 경우 */
    public List<DailyActivity> findByDay(long storeId, LocalDate fromInclusive, LocalDate toExclusive,
                                         ZoneOffset offset) throws IllegalArgumentException {
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("시작일은 종료일보다 앞서야 합니다.");
        }
        int offsetSeconds = offset.getTotalSeconds();
        var startUtc = fromInclusive.atStartOfDay().minusSeconds(offsetSeconds);
        var endUtc = toExclusive.atStartOfDay().minusSeconds(offsetSeconds);

        // 승인과 환불을 먼저 분리 집계해 여러 부분환불이 승인 금액을 중복시키지 않게 한다.
        return jdbc.query("""
                SELECT activity_day, provider, order_placed,
                    SUM(approved_count) AS approved_count, SUM(approved_amount) AS approved_amount,
                    SUM(refund_count) AS refund_count, SUM(refunded_amount) AS refunded_amount
                FROM (
                    SELECT DATE(TIMESTAMPADD(SECOND, ?, p.approved_at)) AS activity_day,
                        p.pg_provider AS provider, o.placed_at IS NOT NULL AS order_placed,
                        COUNT(*) AS approved_count, SUM(p.amount) AS approved_amount,
                        0 AS refund_count, 0 AS refunded_amount
                    FROM payment p
                    JOIN orders o ON o.id = p.order_id AND o.store_id = p.store_id
                    WHERE p.store_id = ? AND p.status IN ('APPROVED', 'CANCELED')
                        AND p.approved_at >= ? AND p.approved_at < ?
                    GROUP BY activity_day, provider, order_placed
                    UNION ALL
                    SELECT DATE(TIMESTAMPADD(SECOND, ?, r.succeeded_at)) AS activity_day,
                        p.pg_provider AS provider, o.placed_at IS NOT NULL AS order_placed,
                        0 AS approved_count, 0 AS approved_amount,
                        COUNT(*) AS refund_count, SUM(r.cancel_amount) AS refunded_amount
                    FROM payment p
                    JOIN orders o ON o.id = p.order_id AND o.store_id = p.store_id
                    JOIN payment_cancel r ON r.payment_id = p.id
                    WHERE p.store_id = ? AND p.status IN ('APPROVED', 'CANCELED') AND r.status = 'SUCCEEDED'
                        AND r.succeeded_at >= ? AND r.succeeded_at < ?
                    GROUP BY activity_day, provider, order_placed
                ) AS activity
                GROUP BY activity_day, provider, order_placed
                ORDER BY activity_day, provider, order_placed
                """, (rs, row) -> new DailyActivity(rs.getObject("activity_day", LocalDate.class),
                rs.getString("provider"), rs.getBoolean("order_placed"),
                rs.getLong("approved_count"), rs.getLong("approved_amount"),
                rs.getLong("refund_count"), rs.getLong("refunded_amount")),
                offsetSeconds, storeId, startUtc, endUtc, offsetSeconds, storeId, startUtc, endUtc);
    }
}
