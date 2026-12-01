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
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** V4.2와 미반영 #21의 V5 주문 제약이 기존 데이터를 유지하며 공존하는지 검증한다. */
class OrderTimeoutMigrationCompatibilityIntegrationTest extends AbstractIntegrationTest {

    @Test
    void timeoutMigrationPreservesLegacyOrdersAndSurvivesPendingV5ConstraintReplacement() throws Exception {
        String catalog = "timeout_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String originalUrl = MYSQL.getJdbcUrl();
        String originalPath = "/" + MYSQL.getDatabaseName() + "?";
        if (!originalUrl.contains(originalPath)) {
            throw new IllegalStateException("격리 테스트 catalog 경로를 확인할 수 없다.");
        }
        String url = originalUrl.replace(originalPath, "/" + catalog + "?");
        try (Connection admin = DriverManager.getConnection(originalUrl, "root", MYSQL.getPassword());
             Statement statement = admin.createStatement()) {
            statement.executeUpdate("CREATE DATABASE `" + catalog
                    + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try {
                DriverManagerDataSource source = new DriverManagerDataSource(url, "root", MYSQL.getPassword());
                JdbcTemplate jdbc = new JdbcTemplate(source);
                Flyway.configure().dataSource(source).locations("classpath:db/migration").target("4.1").load().migrate();
                TestFixtures fixtures = TestFixtures.beforeRequestDeadlineMigration(jdbc);
                String unique = UUID.randomUUID().toString();
                long schoolId = fixtures.createSchool("자동취소업그레이드-" + unique);
                long merchantId = fixtures.createMerchant(
                        String.format("%010d", unique.hashCode() & Integer.MAX_VALUE), new BigDecimal("0.0300"));
                long storeId = fixtures.createStore(merchantId, schoolId, "업그레이드검증매장", "OPEN");
                long memberId = fixtures.createMember(schoolId, "timeout-upgrade-" + unique + "@test.ac.kr", "ACTIVE");
                long requested = fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");
                long pending = fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT");
                jdbc.update("UPDATE orders SET fulfillment_type='TAKEOUT',request_memo='과거 메모' WHERE id=?", requested);
                Map<String, Object> before = readLegacyOrder(jdbc, requested);

                Flyway current = Flyway.configure().dataSource(source).locations("classpath:db/migration")
                        .target("4.2").load();
                current.migrate();
                assertThat(current.info().current().getVersion().getVersion()).isEqualTo("4.2");
                assertThat(readLegacyOrder(jdbc, requested)).isEqualTo(before);
                assertThat(jdbc.queryForObject("SELECT auto_canceled_at FROM orders WHERE id=?", Object.class, requested)).isNull();
                assertThat(jdbc.queryForObject("SELECT auto_canceled_at FROM orders WHERE id=?", Object.class, pending)).isNull();

                Instant canceledAt = Instant.now();
                jdbc.update("UPDATE orders SET status='AUTO_CANCELED',auto_canceled_at=? WHERE id=?", canceledAt, requested);
                assertTimeoutConstraints(jdbc, requested);

                // V5는 기존 ck_orders_placed만 교체한다. 새 독립 자동취소 제약은 남아야 한다.
                try (Connection isolated = source.getConnection()) {
                    ScriptUtils.executeSqlScript(isolated, new ClassPathResource("compatibility/v5_order_placement.sql"));
                }
                assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, requested))
                        .isEqualTo("AUTO_CANCELED");
                assertThat(jdbc.queryForObject("SELECT fulfillment_type FROM orders WHERE id=?", String.class, requested))
                        .isEqualTo("TAKEOUT");
                assertTimeoutConstraints(jdbc, requested);

                jdbc.update("UPDATE orders SET status='REJECTED',rejected_at=?,reject_reason_code='SOLD_OUT' WHERE id=?",
                        canceledAt, pending);
                assertThat(jdbc.queryForObject("SELECT placed_at FROM orders WHERE id=?", Object.class, pending)).isNull();
                assertCheckViolation(() -> jdbc.update("UPDATE orders SET status='AUTO_CANCELED',auto_canceled_at=? WHERE id=?",
                        canceledAt, pending));
            } finally {
                statement.executeUpdate("DROP DATABASE `" + catalog + "`");
            }
        }
    }

    @Test
    void versionEightBackfillsOnlyWaitingOrdersAndPreservesLegacyFields() throws Exception {
        String catalog = "timeout_policy_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String originalUrl = MYSQL.getJdbcUrl();
        String url = originalUrl.replace("/" + MYSQL.getDatabaseName() + "?", "/" + catalog + "?");
        assertThat(url).isNotEqualTo(originalUrl);
        try (Connection admin = DriverManager.getConnection(originalUrl, "root", MYSQL.getPassword());
             Statement statement = admin.createStatement()) {
            statement.executeUpdate("CREATE DATABASE `" + catalog
                    + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try {
                DriverManagerDataSource source = new DriverManagerDataSource(url, "root", MYSQL.getPassword());
                JdbcTemplate jdbc = new JdbcTemplate(source);
                Flyway.configure().dataSource(source).locations("classpath:db/migration").target("7").load().migrate();
                TestFixtures fixtures = TestFixtures.beforeRequestDeadlineMigration(jdbc);
                String unique = UUID.randomUUID().toString();
                long schoolId = fixtures.createSchool("접수시간업그레이드-" + unique);
                long merchantId = fixtures.createMerchant(
                        String.format("%010d", unique.hashCode() & Integer.MAX_VALUE), new BigDecimal("0.0300"));
                long storeId = fixtures.createStore(merchantId, schoolId, "접수시간검증매장", "OPEN");
                long memberId = fixtures.createMember(schoolId, unique + "@test.ac.kr", "ACTIVE");
                long waiting = fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");
                long completed = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
                long pending = fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT");
                Map<String, Object> waitingBefore = readLegacyOrder(jdbc, waiting);
                Map<String, Object> completedBefore = readLegacyOrder(jdbc, completed);
                Map<String, Object> pendingBefore = readLegacyOrder(jdbc, pending);
                LocalDateTime placedAt = jdbc.queryForObject(
                        "SELECT placed_at FROM orders WHERE id=?", LocalDateTime.class, waiting);

                Flyway upgraded = Flyway.configure().dataSource(source).locations("classpath:db/migration")
                        .target("8").load();
                upgraded.migrate();
                assertThat(upgraded.info().current().getVersion().getVersion()).isEqualTo("8");
                assertThat(readLegacyOrder(jdbc, waiting)).isEqualTo(waitingBefore);
                assertThat(readLegacyOrder(jdbc, completed)).isEqualTo(completedBefore);
                assertThat(readLegacyOrder(jdbc, pending)).isEqualTo(pendingBefore);
                assertThat(jdbc.queryForObject("SELECT timeout_seconds FROM order_request_timeout_policy "
                        + "WHERE policy_key='ORDER_ACCEPTANCE'", Integer.class)).isEqualTo(180);
                assertThat(jdbc.queryForObject("SELECT request_deadline_at FROM orders WHERE id=?",
                        LocalDateTime.class, waiting)).isEqualTo(placedAt.plusSeconds(180));
                for (long orderId : new long[]{completed, pending}) {
                    assertThat(jdbc.queryForObject("SELECT request_deadline_at FROM orders WHERE id=?",
                            LocalDateTime.class, orderId)).isNull();
                }
                assertCheckViolation(() -> jdbc.update("UPDATE orders SET request_deadline_at=NULL WHERE id=?", waiting));
                assertCheckViolation(() -> jdbc.update("UPDATE orders SET request_deadline_at=placed_at WHERE id=?", waiting));
                assertCheckViolation(() -> jdbc.update("UPDATE orders SET request_deadline_at=UTC_TIMESTAMP(6) WHERE id=?", pending));
                assertCheckViolation(() -> jdbc.update("UPDATE order_request_timeout_policy SET timeout_seconds=0 "
                        + "WHERE policy_key='ORDER_ACCEPTANCE'"));
            } finally {
                statement.executeUpdate("DROP DATABASE `" + catalog + "`");
            }
        }
    }

    private Map<String, Object> readLegacyOrder(JdbcTemplate jdbc, long orderId) {
        return jdbc.queryForMap("SELECT id,status,member_id,store_id,business_date,pickup_no,placed_at,total_amount,"
                + "request_hash,idempotency_key,request_memo,fulfillment_type,created_at,updated_at FROM orders WHERE id=?", orderId);
    }

    private void assertTimeoutConstraints(JdbcTemplate jdbc, long orderId) {
        assertCheckViolation(() -> jdbc.update("UPDATE orders SET auto_canceled_at=NULL WHERE id=?", orderId));
        assertCheckViolation(() -> jdbc.update("UPDATE orders SET placed_at=NULL,business_date=NULL,pickup_no=NULL WHERE id=?", orderId));
    }

    private void assertCheckViolation(Runnable update) {
        DataAccessException error = assertThrows(DataAccessException.class, update::run);
        assertThat(error.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                sqlError -> assertThat(sqlError.getErrorCode()).isEqualTo(3819));
    }
}
