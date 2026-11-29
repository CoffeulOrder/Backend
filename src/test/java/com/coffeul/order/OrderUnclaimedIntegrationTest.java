package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.lang.reflect.Method;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 미수령 수동 정리의 시각·권한·중복·경합·조회와 결제 비변경을 검증한다. */
@Import(OrderUnclaimedIntegrationTest.FixedClockConfiguration.class)
class OrderUnclaimedIntegrationTest extends AbstractIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-11-29T06:00:00Z");
    private static final AtomicReference<OrderLockSignal> ORDER_LOCK_SIGNAL = new AtomicReference<>();

    private record OrderLockSignal(long orderId, CountDownLatch reached) { }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        Clock cleanupClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        DefaultPointcutAdvisor orderLockSignalAdvisor() {
            StaticMethodMatcherPointcut pointcut = new StaticMethodMatcherPointcut() {
                @Override
                public boolean matches(Method method, Class<?> targetClass) {
                    return method.getName().equals("findByIdForUpdate") && method.getParameterCount() == 1;
                }
            };
            MethodInterceptor signalBeforeRealQuery = invocation -> {
                OrderLockSignal signal = ORDER_LOCK_SIGNAL.get();
                if (signal != null && Long.valueOf(signal.orderId()).equals(invocation.getArguments()[0])) {
                    signal.reached().countDown();
                }
                // 실제 Spring Data query/proxy chain을 유지해 FOR UPDATE를 그대로 실행한다.
                return invocation.proceed();
            };
            return new DefaultPointcutAdvisor(pointcut, signalBeforeRealQuery);
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private TransactionTemplate transaction;

    private TestFixtures fixtures;
    private long merchantId;
    private long merchantPgId;
    private long schoolId;
    private long storeId;
    private long memberId;
    private long staffId;
    private long menuId;
    private String staffAuth;
    private String customerAuth;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbc, Clock.fixed(NOW, ZoneOffset.ofHours(9)));
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("수동정리-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "미수령 정리 매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "cleanup-" + unique + "@test.ac.kr", "ACTIVE");
        staffId = fixtures.createStaffAccount(merchantId, "STAFF", "cleanup-" + unique,
                "testOnlyPassword!", "정리 직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        menuId = fixtures.createMenuItem(storeId, "아메리카노", 4000, false);
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref) "
                + "VALUES (?,'FAKE','fake_cleanup_client','fake://cleanup-test-only')", merchantId);
        merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id=?", Long.class, merchantId);
        staffAuth = token(new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId));
        customerAuth = token(new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null));
    }

    @AfterEach
    void clearOrderLockSignal() {
        ORDER_LOCK_SIGNAL.set(null);
    }

    static Stream<Arguments> readinessCases() {
        return Stream.of(Arguments.of(1000L, 409), Arguments.of(0L, 200), Arguments.of(-1000L, 200));
    }

    @ParameterizedTest
    @MethodSource("readinessCases")
    void enforcesTwentyMinuteBoundaryWithoutRequestingRefund(long offsetNanos, int expectedStatus) throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1200).plusNanos(offsetNanos));
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                .andExpect(status().is(expectedStatus));
        assertThat(orderStatus(orderId)).isEqualTo(expectedStatus == 200 ? "UNCLAIMED" : "READY");
        assertPaymentUnchanged(orderId);
        assertThat(cleanupHistoryCount(orderId)).isEqualTo(expectedStatus == 200 ? 1 : 0);
    }

    @Test
    void repeatedCleanupKeepsOneHistoryAndOriginalTimestamp() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1300));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("UNCLAIMED"))
                    .andExpect(jsonPath("$.data.unclaimedAt").value(kstNow()));
        }
        assertThat(cleanupHistoryCount(orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT actor_id FROM order_status_history WHERE order_id=? AND to_status='UNCLAIMED'",
                Long.class, orderId)).isEqualTo(staffId);
        assertPaymentUnchanged(orderId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "ACCEPTED", "MAKING", "COMPLETED", "CANCELED", "REJECTED", "EXPIRED"})
    void rejectsOrdersOutsideReady(String originalStatus) throws Exception {
        long orderId = paidOrder(originalStatus, NOW.minusSeconds(3600));
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OD006"))
                .andExpect(jsonPath("$.data.currentStatus").value(originalStatus));
        assertThat(orderStatus(orderId)).isEqualTo(originalStatus);
        assertPaymentUnchanged(orderId);
    }

    @Test
    void usesReadyAtRatherThanPlacementAndReturnsAvailability() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1199));
        jdbc.update("UPDATE orders SET placed_at=? WHERE id=?", Timestamp.from(NOW.minusSeconds(7200)), orderId);
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.currentStatus").value("READY"))
                .andExpect(jsonPath("$.data.cleanupAvailableAt").exists());
        assertThat(orderStatus(orderId)).isEqualTo("READY");
        assertPaymentUnchanged(orderId);
    }

    @Test
    void refusesMissingReadinessTimestamp() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1300));
        jdbc.update("UPDATE orders SET ready_at=NULL WHERE id=?", orderId);
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OD006"));
        assertPaymentUnchanged(orderId);
    }

    @Test
    void cleanupDoesNotUseRefundWindowAsAnExpiry() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(96 * 3600));
        jdbc.update("UPDATE payment SET approved_at=? WHERE order_id=?", Timestamp.from(NOW.minusSeconds(96 * 3600)), orderId);
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                .andExpect(status().isOk());
        assertThat(orderStatus(orderId)).isEqualTo("UNCLAIMED");
        assertPaymentUnchanged(orderId);
    }

    @Test
    void enforcesCustomerAndStoreIsolation() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1300));
        long otherStaff = fixtures.createStaffAccount(merchantId, "STAFF", "other-cleanup-" + UUID.randomUUID(),
                "testOnlyPassword!", "다른 직원", "ACTIVE");
        String otherAuth = token(new AuthUser(otherStaff, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId));
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId)).andExpect(status().isUnauthorized());
        for (String auth : List.of(customerAuth, otherAuth)) {
            mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", auth))
                    .andExpect(status().isForbidden());
        }
        assertThat(orderStatus(orderId)).isEqualTo("READY");
        assertPaymentUnchanged(orderId);
    }

    @Test
    void checksCurrentStaffRoleAndMissingOrders() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1300));
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", Long.MAX_VALUE).header("Authorization", staffAuth))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OD005"));
        jdbc.update("UPDATE staff_account SET role='OWNER' WHERE id=?", staffId);
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                .andExpect(status().isForbidden());
        assertPaymentUnchanged(orderId);
    }

    @Test
    void cleanupRechecksStaffRevocationAfterWaitingForTheOrderLock() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1300));
        CountDownLatch orderLocked = new CountDownLatch(1);
        CountDownLatch releaseOrder = new CountDownLatch(1);
        CountDownLatch cleanupReachedOrderLock = new CountDownLatch(1);
        ORDER_LOCK_SIGNAL.set(new OrderLockSignal(orderId, cleanupReachedOrderLock));

        try (var executor = Executors.newFixedThreadPool(2)) {
            var holder = executor.submit(() -> transaction.executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, orderId);
                orderLocked.countDown();
                try {
                    if (!releaseOrder.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("정리 주문 잠금 해제 대기 초과");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("정리 주문 잠금 대기 중단", error);
                }
            }));
            try {
                assertThat(orderLocked.await(5, TimeUnit.SECONDS)).isTrue();
                var cleanup = executor.submit(() -> mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId)
                        .header("Authorization", staffAuth)).andReturn());
                assertThat(cleanupReachedOrderLock.await(5, TimeUnit.SECONDS)).isTrue();
                jdbc.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", staffId);
                releaseOrder.countDown();
                var response = cleanup.get(15, TimeUnit.SECONDS);
                assertThat(response.getResponse().getStatus()).isEqualTo(403);
                assertThat(response.getResponse().getContentAsString()).contains("AUTH_004");
            } finally {
                releaseOrder.countDown();
            }
            holder.get(15, TimeUnit.SECONDS);
        }
        assertThat(orderStatus(orderId)).isEqualTo("READY");
        assertThat(cleanupHistoryCount(orderId)).isZero();
        assertPaymentUnchanged(orderId);
    }

    @Test
    void cleanupAndPickupCompletionCannotBothWin() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1300));
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Integer> cleanup = () -> {
                start.await();
                return mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId)
                        .header("Authorization", staffAuth)).andReturn().getResponse().getStatus();
            };
            Callable<Integer> complete = () -> {
                start.await();
                return mvc.perform(post("/api/v1/staff/orders/{orderId}/complete", orderId)
                        .header("Authorization", staffAuth)).andReturn().getResponse().getStatus();
            };
            var first = executor.submit(cleanup);
            var second = executor.submit(complete);
            start.countDown();
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(orderStatus(orderId)).isIn("UNCLAIMED", "COMPLETED");
        assertPaymentUnchanged(orderId);
    }

    @Test
    void exposesCleanupInHistoryAndDetailAndRemovesItFromActive() throws Exception {
        long orderId = paidOrder("READY", NOW.minusSeconds(1300));
        mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", orderId).header("Authorization", staffAuth))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", staffAuth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.orders.length()").value(0));
        mvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId).header("Authorization", staffAuth)
                        .param("date", "2026-11-29"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.unclaimed").value(1))
                .andExpect(jsonPath("$.data.orders[0].status").value("UNCLAIMED"))
                .andExpect(jsonPath("$.data.orders[0].unclaimedAt").value(kstNow()));
        for (String route : List.of("/api/v1/staff/orders/{orderId}", "/api/v1/orders/{orderId}")) {
            String auth = route.contains("/staff/") ? staffAuth : customerAuth;
            mvc.perform(get(route, orderId).header("Authorization", auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("UNCLAIMED"))
                    .andExpect(jsonPath("$.data.timeline.unclaimedAt").value(kstNow()));
        }
        assertPaymentUnchanged(orderId);
    }

    private long paidOrder(String originalStatus, Instant readyAt) {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, originalStatus);
        jdbc.update("UPDATE orders SET ready_at=?,placed_at=CASE WHEN placed_at IS NULL THEN NULL ELSE ? END WHERE id=?",
                Timestamp.from(readyAt), Timestamp.from(readyAt.minusSeconds(300)), orderId);
        fixtures.createOrderLine(orderId, menuId, "아메리카노", 4000, 1);
        jdbc.update("INSERT INTO payment (order_id,store_id,merchant_pg_id,pg_provider,attempt_no,pg_order_id,"
                        + "payment_key,amount,status,approved_at,confirm_idempotency_key) VALUES (?,?,?,'FAKE',1,?,?,4000,'APPROVED',?,?)",
                orderId, storeId, merchantPgId, "cleanup-payment-" + UUID.randomUUID(),
                "cleanup-transaction-" + UUID.randomUUID(), Timestamp.from(NOW.minusSeconds(2400)), UUID.randomUUID().toString());
        return orderId;
    }

    private String orderStatus(long orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, orderId);
    }

    private int cleanupHistoryCount(long orderId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='UNCLAIMED'",
                Integer.class, orderId);
    }

    private void assertPaymentUnchanged(long orderId) {
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE order_id=?", String.class, orderId)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?",
                Integer.class, orderId)).isZero();
    }

    private String token(AuthUser user) {
        return "Bearer " + tokens.encode(user, Instant.now());
    }

    private String kstNow() {
        return NOW.atOffset(ZoneOffset.ofHours(9)).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }
}
