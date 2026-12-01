package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.support.TestFixtures;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 고유 catalog에서 V4.2 기존 행을 V4.3으로 업그레이드하고 미반영 V5와의 제약 공존을 검증한다. */
class OrderStaffRefundMigrationCompatibilityIntegrationTest extends AbstractIntegrationTest {

    @Test
    void upgradePreservesLegacyRefundsAndRetainsNewConstraintsAfterPendingV5() throws Exception {
        String catalog = "staff_refund_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String originalUrl = MYSQL.getJdbcUrl();
        String originalPath = "/" + MYSQL.getDatabaseName() + "?";
        if (!originalUrl.contains(originalPath)) {
            throw new IllegalStateException("격리 테스트 catalog 경로를 확인할 수 없다.");
        }
        String isolatedUrl = originalUrl.replace(originalPath, "/" + catalog + "?");
        // 공유 catalog에는 DML을 수행하지 않는다. 이 연결은 고유 catalog 생성·삭제에만 쓴다.
        try (Connection admin = DriverManager.getConnection(originalUrl, "root", MYSQL.getPassword());
             Statement statement = admin.createStatement()) {
            statement.executeUpdate("CREATE DATABASE `" + catalog
                    + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try {
                DriverManagerDataSource source = new DriverManagerDataSource(isolatedUrl, "root", MYSQL.getPassword());
                JdbcTemplate jdbc = new JdbcTemplate(source);
                assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo(catalog);
                Flyway.configure().dataSource(source).locations("classpath:db/migration").target("4.2").load().migrate();
                Legacy legacy = seedLegacyData(jdbc);
                Map<String, List<Map<String, Object>>> before = existingData(jdbc);

                Flyway upgraded = Flyway.configure().dataSource(source).locations("classpath:db/migration")
                        .target("4.3").load();
                upgraded.migrate();
                assertThat(upgraded.info().current().getVersion().getVersion()).isEqualTo("4.3");
                assertThat(existingData(jdbc)).isEqualTo(before);
                assertLegacyDefaults(jdbc, legacy);
                assertPolicyConstraints(jdbc);
                assertStaffRequestConstraints(jdbc, legacy);
                prepareNewStates(jdbc, legacy);
                assertNewStateConstraints(jdbc, legacy);

                // V5는 ck_orders_placed만 교체한다. 새 정리·환불·자동취소 제약이 함께 남아야 한다.
                try (Connection isolated = source.getConnection()) {
                    ScriptUtils.executeSqlScript(isolated, new ClassPathResource("compatibility/v5_order_placement.sql"));
                }
                assertNewStateConstraints(jdbc, legacy);
                assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, legacy.autoCanceled()))
                        .isEqualTo("AUTO_CANCELED");
                assertSqlViolation(3819, () -> jdbc.update("UPDATE orders SET auto_canceled_at=NULL WHERE id=?",
                        legacy.autoCanceled()));
                assertThat(jdbc.queryForObject("SELECT request_type FROM payment_cancel WHERE id=?", String.class,
                        legacy.legacyCancellation())).isEqualTo("ORDER_CANCEL");

                jdbc.update("UPDATE orders SET status='REJECTED',rejected_at=?,reject_reason_code='SOLD_OUT' WHERE id=?",
                        Instant.now(), legacy.pending());
                assertThat(jdbc.queryForObject("SELECT placed_at FROM orders WHERE id=?", Object.class, legacy.pending())).isNull();
                assertSqlViolation(3819, () -> jdbc.update("UPDATE orders SET status='UNCLAIMED',unclaimed_at=? WHERE id=?",
                        Instant.now(), legacy.pending()));
            } finally {
                statement.executeUpdate("DROP DATABASE `" + catalog + "`");
            }
        }
    }

    private Legacy seedLegacyData(JdbcTemplate jdbc) {
        TestFixtures fixtures = TestFixtures.beforeRequestDeadlineMigration(jdbc);
        String unique = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("환불업그레이드-" + unique);
        long merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        long storeId = fixtures.createStore(merchantId, schoolId, "환불업그레이드검증매장", "OPEN");
        long memberId = fixtures.createMember(schoolId, "refund-upgrade-" + unique + "@test.ac.kr", "ACTIVE");
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "migration-" + unique,
                UUID.randomUUID().toString(), "업그레이드직원", "ACTIVE");
        long menuId = fixtures.createMenuItem(storeId, "과거 주문 메뉴", 4000, false);

        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref) "
                + "VALUES (?,'FAKE','migration-client','fake://isolated-migration')", merchantId);
        long merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id=?", Long.class, merchantId);
        long canceled = fixtures.createOrder(memberId, storeId, schoolId, "CANCELED");
        long partial = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        long full = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        long ready = fixtures.createOrder(memberId, storeId, schoolId, "READY");
        long pending = fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT");
        long autoCanceled = fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");
        Instant now = Instant.now();
        jdbc.update("UPDATE orders SET canceled_at=? WHERE id=?", now, canceled);
        jdbc.update("UPDATE orders SET completed_at=?,fulfillment_type='TAKEOUT',request_memo='기존 합성 메모' WHERE id IN (?,?)",
                now, partial, full);
        jdbc.update("UPDATE orders SET ready_at=? WHERE id=?", now.minusSeconds(1800), ready);
        jdbc.update("UPDATE orders SET status='AUTO_CANCELED',auto_canceled_at=? WHERE id=?", now, autoCanceled);
        fixtures.createOrderLine(partial, menuId, "과거 주문시점 메뉴", 4000, 1);
        jdbc.update("INSERT INTO order_status_history (order_id,from_status,to_status,actor_type,reason) "
                + "VALUES (?,'READY','COMPLETED','SYSTEM','업그레이드 전 합성 이력')", partial);

        long canceledPayment = insertPayment(jdbc, canceled, storeId, merchantPgId, "CANCELED", now);
        long partialPayment = insertPayment(jdbc, partial, storeId, merchantPgId, "APPROVED", now);
        long fullPayment = insertPayment(jdbc, full, storeId, merchantPgId, "APPROVED", now);
        jdbc.update("INSERT INTO payment_cancel (payment_id,cancel_amount,cancel_reason,requested_by_type,status,"
                        + "idempotency_key,attempt_count,succeeded_at) VALUES (?,4000,'기존 전액 취소','CUSTOMER','SUCCEEDED',?,2,?)",
                canceledPayment, UUID.randomUUID().toString(), now);
        long cancellation = jdbc.queryForObject("SELECT id FROM payment_cancel WHERE payment_id=?", Long.class, canceledPayment);
        return new Legacy(partial, full, ready, pending, autoCanceled, partialPayment, fullPayment, cancellation, staffId);
    }

    private long insertPayment(JdbcTemplate jdbc, long orderId, long storeId, long merchantPgId, String status, Instant now) {
        jdbc.update("INSERT INTO payment (order_id,store_id,merchant_pg_id,pg_provider,attempt_no,pg_order_id,payment_key,"
                        + "amount,status,approved_at,canceled_at,confirm_idempotency_key) VALUES (?,?,?,'FAKE',1,?,?,4000,?,?,?,?)",
                orderId, storeId, merchantPgId, "migration-order-" + orderId, "migration-approved-" + orderId,
                status, now, "CANCELED".equals(status) ? now : null, UUID.randomUUID().toString());
        return jdbc.queryForObject("SELECT id FROM payment WHERE order_id=?", Long.class, orderId);
    }

    private void assertLegacyDefaults(JdbcTemplate jdbc, Legacy legacy) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE unclaimed_at IS NOT NULL "
                + "OR partially_refunded_at IS NOT NULL OR refunded_at IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_cancel WHERE id=? AND request_type='ORDER_CANCEL' "
                        + "AND client_idempotency_key IS NULL AND requested_by_id IS NULL AND customer_memo IS NULL "
                        + "AND policy_hours_snapshot IS NULL AND pg_remaining_amount IS NULL",
                Integer.class, legacy.legacyCancellation())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_refund_policy", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT refund_window_hours FROM payment_refund_policy WHERE policy_key='STAFF_REFUND'",
                Integer.class)).isEqualTo(72);
    }

    private void assertPolicyConstraints(JdbcTemplate jdbc) {
        assertSqlViolation(3819, () -> jdbc.update("UPDATE payment_refund_policy SET refund_window_hours=0 WHERE policy_key='STAFF_REFUND'"));
        assertSqlViolation(3819, () -> jdbc.update("UPDATE payment_refund_policy SET refund_window_hours=-1 WHERE policy_key='STAFF_REFUND'"));
        assertThat(jdbc.update("UPDATE payment_refund_policy SET refund_window_hours=48 WHERE policy_key='STAFF_REFUND'"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT refund_window_hours FROM payment_refund_policy WHERE policy_key='STAFF_REFUND'",
                Integer.class)).isEqualTo(48);
        jdbc.update("UPDATE payment_refund_policy SET refund_window_hours=72 WHERE policy_key='STAFF_REFUND'");
    }

    private void assertStaffRequestConstraints(JdbcTemplate jdbc, Legacy legacy) {
        insertStaffRequest(jdbc, legacy.partialPayment(), legacy.staffId(), "refund-Case");
        assertSqlViolation(1062, () -> insertStaffRequest(jdbc, legacy.partialPayment(), legacy.staffId(), "refund-Case"));
        // DB 키는 결제별 범위이며 대소문자를 구분한다. 대기 1건 제한은 API 잠금 경로가 별도로 보장한다.
        insertStaffRequest(jdbc, legacy.partialPayment(), legacy.staffId(), "refund-case");
        insertStaffRequest(jdbc, legacy.fullPayment(), legacy.staffId(), "refund-Case");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_cancel WHERE request_type='STAFF_REFUND'", Integer.class))
                .isEqualTo(3);

        assertSqlViolation(3819, () -> jdbc.update("UPDATE payment_cancel SET requested_by_id=NULL WHERE payment_id=? "
                + "AND client_idempotency_key='refund-Case'", legacy.partialPayment()));
        assertSqlViolation(3819, () -> jdbc.update("UPDATE payment_cancel SET requested_by_type='CUSTOMER' WHERE payment_id=? "
                + "AND client_idempotency_key='refund-Case'", legacy.partialPayment()));
        assertSqlViolation(3819, () -> jdbc.update("UPDATE payment_cancel SET policy_hours_snapshot=NULL WHERE payment_id=? "
                + "AND client_idempotency_key='refund-Case'", legacy.partialPayment()));
        assertSqlViolation(3819, () -> jdbc.update("UPDATE payment_cancel SET pg_remaining_amount=499 WHERE payment_id=? "
                + "AND client_idempotency_key='refund-Case'", legacy.partialPayment()));
        assertSqlViolation(3819, () -> jdbc.update("UPDATE payment_cancel SET request_type='UNKNOWN' WHERE id=?",
                legacy.legacyCancellation()));
    }

    private void insertStaffRequest(JdbcTemplate jdbc, long paymentId, long staffId, String clientKey) {
        jdbc.update("INSERT INTO payment_cancel (payment_id,cancel_amount,cancel_reason,requested_by_type,status,"
                        + "idempotency_key,request_type,client_idempotency_key,requested_by_id,customer_memo,"
                        + "policy_hours_snapshot,pg_remaining_amount) "
                        + "VALUES (?,500,'합성 부분 환불','STAFF','REQUESTED',?,'STAFF_REFUND',?,?,'합성 고객 메모',72,4000)",
                paymentId, UUID.randomUUID().toString(), clientKey, staffId);
    }

    private void prepareNewStates(JdbcTemplate jdbc, Legacy legacy) {
        Instant now = Instant.now();
        assertSqlViolation(3819, () -> jdbc.update("UPDATE orders SET status='UNCLAIMED' WHERE id=?", legacy.ready()));
        assertSqlViolation(3819, () -> jdbc.update("UPDATE orders SET status='PARTIALLY_REFUNDED' WHERE id=?", legacy.partial()));
        assertSqlViolation(3819, () -> jdbc.update("UPDATE orders SET status='REFUNDED' WHERE id=?", legacy.full()));
        jdbc.update("UPDATE orders SET status='UNCLAIMED',unclaimed_at=? WHERE id=?", now, legacy.ready());
        jdbc.update("UPDATE orders SET status='PARTIALLY_REFUNDED',partially_refunded_at=? WHERE id=?", now, legacy.partial());
        jdbc.update("UPDATE orders SET status='REFUNDED',refunded_at=? WHERE id=?", now, legacy.full());
    }

    private void assertNewStateConstraints(JdbcTemplate jdbc, Legacy legacy) {
        Map<Long, String> timestampColumns = Map.of(legacy.ready(), "unclaimed_at",
                legacy.partial(), "partially_refunded_at", legacy.full(), "refunded_at");
        for (var entry : timestampColumns.entrySet()) {
            // 컬럼명은 위 고정 상수 세 개에서만 온다.
            assertSqlViolation(3819, () -> jdbc.update("UPDATE orders SET " + entry.getValue() + "=NULL WHERE id=?", entry.getKey()));
            assertSqlViolation(3819, () -> jdbc.update("UPDATE orders SET placed_at=NULL,business_date=NULL,pickup_no=NULL WHERE id=?",
                    entry.getKey()));
        }
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, legacy.ready())).isEqualTo("UNCLAIMED");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, legacy.partial())).isEqualTo("PARTIALLY_REFUNDED");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, legacy.full())).isEqualTo("REFUNDED");
    }

    private Map<String, List<Map<String, Object>>> existingData(JdbcTemplate jdbc) {
        return Map.of(
                "orders", jdbc.queryForList("SELECT id,order_code,member_id,store_id,school_id,status,business_date,pickup_no,"
                        + "subtotal_amount,discount_amount,total_amount,request_memo,fulfillment_type,request_hash,idempotency_key,"
                        + "expires_at,placed_at,ready_at,completed_at,canceled_at,auto_canceled_at,created_at,updated_at FROM orders ORDER BY id"),
                "lines", jdbc.queryForList("SELECT id,order_id,menu_item_id,menu_name_snapshot,base_price_snapshot,unit_price,quantity,"
                        + "line_amount,created_at FROM order_line ORDER BY id"),
                "payments", jdbc.queryForList("SELECT id,order_id,store_id,merchant_pg_id,pg_provider,attempt_no,amount,status,"
                        + "approved_at,canceled_at,created_at,updated_at FROM payment ORDER BY id"),
                "refunds", jdbc.queryForList("SELECT id,payment_id,cancel_amount,cancel_reason,requested_by_type,status,"
                        + "idempotency_key,attempt_count,next_retry_at,succeeded_at,created_at,updated_at FROM payment_cancel ORDER BY id"),
                "history", jdbc.queryForList("SELECT id,order_id,from_status,to_status,actor_type,actor_id,reason,created_at "
                        + "FROM order_status_history ORDER BY id"));
    }

    private void assertSqlViolation(int expectedCode, Runnable update) {
        DataAccessException error = assertThrows(DataAccessException.class, update::run);
        assertThat(error.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                sqlError -> assertThat(sqlError.getErrorCode()).isEqualTo(expectedCode));
    }

    private record Legacy(long partial, long full, long ready, long pending, long autoCanceled,
                          long partialPayment, long fullPayment, long legacyCancellation, long staffId) { }
}
