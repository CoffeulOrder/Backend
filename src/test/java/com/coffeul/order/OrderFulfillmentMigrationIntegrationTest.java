package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.support.TestFixtures;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 공유 MySQL 컨테이너의 별도 catalog에서 기존 V4 데이터를 실제 V4.1로 업그레이드한다. */
class OrderFulfillmentMigrationIntegrationTest extends AbstractIntegrationTest {

    @Test
    void upgradingV4PreservesExistingDataAndAddsNullableValidatedFulfillment() throws Exception {
        String catalog = "fulfillment_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String originalUrl = MYSQL.getJdbcUrl();
        String originalCatalogPath = "/" + MYSQL.getDatabaseName() + "?";
        if (!originalUrl.contains(originalCatalogPath)) {
            throw new IllegalStateException("공유 테스트 컨테이너의 catalog 경로를 확인할 수 없다.");
        }
        String catalogUrl = originalUrl.replace(originalCatalogPath, "/" + catalog + "?");

        // 이 자격은 AbstractIntegrationTest가 만든 로컬 합성 컨테이너에서만 사용한다.
        // 기존 coffeul catalog에는 조회·변경을 하지 않고 고유한 임시 catalog만 생성·삭제한다.
        try (Connection admin = DriverManager.getConnection(originalUrl, "root", MYSQL.getPassword());
             Statement statement = admin.createStatement()) {
            statement.executeUpdate("CREATE DATABASE `" + catalog
                    + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try {
                DriverManagerDataSource dataSource = new DriverManagerDataSource(
                        catalogUrl, "root", MYSQL.getPassword());
                JdbcTemplate jdbc = new JdbcTemplate(dataSource);

                Flyway previous = Flyway.configure().dataSource(dataSource)
                        .locations("classpath:db/migration").target("4").load();
                previous.migrate();
                assertThat(previous.info().current().getVersion().getVersion()).isEqualTo("4");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns "
                                + "WHERE table_schema=? AND table_name='orders' AND column_name='fulfillment_type'",
                        Integer.class, catalog)).isZero();

                List<Long> existingOrderIds = seedExistingV4Data(jdbc);
                Map<String, List<Map<String, Object>>> before = existingData(jdbc);

                Flyway current = Flyway.configure().dataSource(dataSource)
                        .locations("classpath:db/migration").target("4.1").load();
                current.migrate();

                assertThat(current.info().current().getVersion().getVersion()).isEqualTo("4.1");
                assertThat(existingData(jdbc)).isEqualTo(before);
                assertThat(jdbc.queryForList("SELECT id FROM orders WHERE fulfillment_type IS NULL ORDER BY id",
                        Long.class)).containsExactlyElementsOf(existingOrderIds);
                Map<String, Object> column = jdbc.queryForMap(
                        "SELECT is_nullable, column_default FROM information_schema.columns "
                                + "WHERE table_schema=? AND table_name='orders' AND column_name='fulfillment_type'",
                        catalog);
                assertThat(column.get("IS_NULLABLE")).isEqualTo("YES");
                assertThat(column.get("COLUMN_DEFAULT")).isNull();

                long orderId = existingOrderIds.getFirst();
                for (String fulfillmentType : List.of("DINE_IN", "TAKEOUT")) {
                    assertThat(jdbc.update("UPDATE orders SET fulfillment_type=? WHERE id=?",
                            fulfillmentType, orderId)).isEqualTo(1);
                    assertThat(jdbc.queryForObject("SELECT fulfillment_type FROM orders WHERE id=?",
                            String.class, orderId)).isEqualTo(fulfillmentType);
                }
                for (String invalidType : List.of("DELIVERY", "dine_in", "")) {
                    DataAccessException error = assertThrows(DataAccessException.class,
                            () -> jdbc.update("UPDATE orders SET fulfillment_type=? WHERE id=?", invalidType, orderId));
                    assertThat(error.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                            sqlError -> assertThat(sqlError.getErrorCode()).isEqualTo(3819));
                    assertThat(jdbc.queryForObject("SELECT fulfillment_type FROM orders WHERE id=?",
                            String.class, orderId)).isEqualTo("TAKEOUT");
                }
                jdbc.update("UPDATE orders SET fulfillment_type=NULL WHERE id=?", orderId);
                assertThat(jdbc.queryForObject("SELECT fulfillment_type FROM orders WHERE id=?",
                        String.class, orderId)).isNull();
            } finally {
                statement.executeUpdate("DROP DATABASE `" + catalog + "`");
            }
        }
    }

    private List<Long> seedExistingV4Data(JdbcTemplate jdbc) throws Exception {
        TestFixtures fixtures = TestFixtures.beforeRequestDeadlineMigration(jdbc);
        String unique = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("업그레이드검증-" + unique);
        long merchantId = fixtures.createMerchant(
                String.format("%010d", unique.hashCode() & Integer.MAX_VALUE), new BigDecimal("0.0300"));
        long storeId = fixtures.createStore(merchantId, schoolId, "업그레이드검증매장", "OPEN");
        long memberId = fixtures.createMember(schoolId, "migration-" + unique + "@test.ac.kr", "ACTIVE");
        long menuId = fixtures.createMenuItem(storeId, "과거 아메리카노", 4000, false);
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref) "
                        + "VALUES (?,'FAKE','fake_migration_client','fake://migration-test-only')", merchantId);
        Long merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id=?",
                Long.class, merchantId);

        long requested = fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");
        long completed = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        long pending = fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT");
        List<Long> orderIds = List.of(requested, completed, pending);
        for (long orderId : orderIds) {
            String memo = "기존 요청사항 " + orderId;
            String canonical = storeId + "|" + menuId + ":1:|" + memo + "|true";
            String requestHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
            jdbc.update("UPDATE orders SET request_memo=?,request_hash=? WHERE id=?", memo, requestHash, orderId);
            fixtures.createOrderLine(orderId, menuId, "과거 주문시점 아메리카노", 4000, 1);
            boolean approved = orderId != pending;
            jdbc.update("INSERT INTO payment (order_id,store_id,merchant_pg_id,pg_provider,attempt_no,pg_order_id,"
                            + "payment_key,amount,status,approved_at,confirm_idempotency_key) "
                            + "VALUES (?,?,?,'FAKE',1,?,?,4000,?,?,?)",
                    orderId, storeId, merchantPgId, "migration-order-" + orderId,
                    approved ? "fake-migration-approved-" + orderId : null,
                    approved ? "APPROVED" : "READY", approved ? Instant.now() : null,
                    UUID.randomUUID().toString());
            jdbc.update("INSERT INTO order_status_history (order_id,from_status,to_status,actor_type,reason) "
                            + "VALUES (?,NULL,?,'SYSTEM','업그레이드 전 합성 이력')",
                    orderId, approved ? "REQUESTED" : "PENDING_PAYMENT");
        }
        Long pendingPayment = jdbc.queryForObject("SELECT id FROM payment WHERE order_id=?", Long.class, pending);
        jdbc.update("INSERT INTO payment_reconciliation (payment_id,status,attempt_count,next_retry_at) "
                + "VALUES (?,'WAITING',2,?)", pendingPayment, Instant.now().plusSeconds(60));
        return orderIds;
    }

    private Map<String, List<Map<String, Object>>> existingData(JdbcTemplate jdbc) {
        return Map.of(
                "members", jdbc.queryForList("SELECT id,school_id,email,name,status FROM member ORDER BY id"),
                "menus", jdbc.queryForList("SELECT id,store_id,name,base_price,is_sold_out,status,created_at,updated_at "
                        + "FROM menu_item ORDER BY id"),
                "orders", jdbc.queryForList("SELECT id,order_code,member_id,store_id,school_id,status,business_date,"
                        + "pickup_no,subtotal_amount,discount_amount,total_amount,request_memo,request_hash,"
                        + "idempotency_key,expires_at,placed_at,created_at,updated_at FROM orders ORDER BY id"),
                "lines", jdbc.queryForList("SELECT id,order_id,menu_item_id,menu_name_snapshot,base_price_snapshot,"
                        + "unit_price,quantity,line_amount,created_at FROM order_line ORDER BY id"),
                "payments", jdbc.queryForList("SELECT id,order_id,store_id,merchant_pg_id,pg_provider,attempt_no,"
                        + "amount,status,approved_at,created_at,updated_at FROM payment ORDER BY id"),
                "reconciliation", jdbc.queryForList("SELECT payment_id,status,attempt_count,next_retry_at,"
                        + "last_error_code,created_at,updated_at FROM payment_reconciliation ORDER BY payment_id"),
                "history", jdbc.queryForList("SELECT id,order_id,from_status,to_status,actor_type,actor_id,reason,"
                        + "created_at FROM order_status_history ORDER BY id"));
    }
}
