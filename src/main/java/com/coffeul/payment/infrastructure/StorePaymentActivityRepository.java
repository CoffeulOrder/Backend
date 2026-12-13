package com.coffeul.payment.infrastructure;

import com.coffeul.payment.api.StoreSalesReadApi;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/** 매장별 결제 승인과 성공 환불의 일별 집계. 운영 매출에 포함할 범위는 호출 계약에서 정한다. */
@Repository
public class StorePaymentActivityRepository implements StoreSalesReadApi {
    private static final String APPROVED_ORDERS = """
                FROM payment p
                JOIN orders o ON o.id = p.order_id AND o.store_id = p.store_id
                WHERE p.store_id = ? AND p.status IN ('APPROVED', 'CANCELED') AND o.placed_at IS NOT NULL
                    AND p.approved_at >= ? AND p.approved_at < ?
            """;
    private final JdbcTemplate jdbc;

    public StorePaymentActivityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record DailyActivity(LocalDate day, String provider, boolean orderPlaced,
                                long approvedPaymentCount, long approvedAmount,
                                long successfulRefundCount, long refundedAmount) {
    }

    @Override
    @Transactional(readOnly = true)
    public SalesData readByApprovalDate(long storeId, LocalDate fromInclusive, LocalDate toExclusive,
                                        ZoneOffset offset) {
        int offsetSeconds = offset.getTotalSeconds();
        var startUtc = fromInclusive.atStartOfDay().minusSeconds(offsetSeconds);
        var endUtc = toExclusive.atStartOfDay().minusSeconds(offsetSeconds);
        List<HourlySales> sales = jdbc.query("""
                WITH approved AS (
                    SELECT p.id, p.amount, TIMESTAMPADD(SECOND, ?, p.approved_at) AS approved_local
                """ + APPROVED_ORDERS + """
                ), refunds AS (
                    SELECT r.payment_id, SUM(r.cancel_amount) AS amount, COUNT(*) AS transaction_count
                    FROM payment_cancel r JOIN approved a ON a.id = r.payment_id
                    WHERE r.status = 'SUCCEEDED' AND r.succeeded_at IS NOT NULL
                    GROUP BY r.payment_id
                )
                SELECT DATE(a.approved_local) AS sales_date, HOUR(a.approved_local) AS sales_hour,
                    SUM(a.amount) AS gross_amount, COUNT(*) AS order_count,
                    COALESCE(SUM(r.amount), 0) AS refunded_amount, COUNT(r.payment_id) AS refunded_order_count,
                    COALESCE(SUM(r.transaction_count), 0) AS refund_transaction_count
                FROM approved a LEFT JOIN refunds r ON r.payment_id = a.id
                GROUP BY sales_date, sales_hour
                ORDER BY sales_date, sales_hour
                """, (rs, row) -> new HourlySales(rs.getObject("sales_date", LocalDate.class), rs.getInt("sales_hour"),
                rs.getLong("gross_amount"), rs.getLong("order_count"), rs.getLong("refunded_amount"),
                rs.getLong("refunded_order_count"), rs.getLong("refund_transaction_count")),
                offsetSeconds, storeId, startUtc, endUtc);
        List<MenuSales> topMenus = jdbc.query("""
                WITH approved AS (
                    SELECT p.order_id, p.approved_at
                """ + APPROVED_ORDERS + """
                ), ranked AS (
                    SELECT l.menu_item_id, l.menu_name_snapshot,
                        SUM(l.quantity) OVER (PARTITION BY l.menu_item_id) AS quantity,
                        SUM(l.line_amount) OVER (PARTITION BY l.menu_item_id) AS line_amount,
                        ROW_NUMBER() OVER (PARTITION BY l.menu_item_id ORDER BY a.approved_at DESC, l.id DESC) AS latest
                    FROM approved a JOIN order_line l ON l.order_id = a.order_id
                )
                SELECT menu_item_id, menu_name_snapshot, quantity, line_amount
                FROM ranked WHERE latest = 1 ORDER BY quantity DESC, menu_item_id LIMIT 5
                """, (rs, row) -> new MenuSales(rs.getLong("menu_item_id"), rs.getString("menu_name_snapshot"),
                rs.getLong("quantity"), rs.getLong("line_amount")), storeId, startUtc, endUtc);
        return new SalesData(sales, topMenus);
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
