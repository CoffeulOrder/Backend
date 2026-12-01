package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.common.error.BusinessException;
import com.coffeul.order.api.OrderQueryApi;
import com.coffeul.order.application.OrderRequestTimeoutJob;
import com.coffeul.order.application.OrderRequestTimeoutService;
import com.coffeul.payment.api.PaymentCancellationApi;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.application.PaymentCancellationProcessor;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 접수 대기 자동 취소와 영속 환불 작업을 실제 MySQL·모의 PG로 검증한다. */
@ActiveProfiles("dev")
@Import(OrderRequestTimeoutIntegrationTest.OrderClockConfiguration.class)
@TestPropertySource(properties = {"coffeul.payment.gateway=portone", "coffeul.payment.cancel.batch-size=100",
        "coffeul.order.request-timeout.batch-size=2"})
class OrderRequestTimeoutIntegrationTest extends AbstractIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-01-01T03:00:00Z");
    private static final String TEST_PASSWORD = "testPassword123!";
    private static final String STORE = "store-request-timeout-test";
    private static final String CHANNEL = "channel-request-timeout-test";
    private static final String TIMEOUT_REASON = "접수 대기 3분 초과";
    private static final int AMOUNT = 4000;

    @TestConfiguration(proxyBeanMethods = false)
    static class OrderClockConfiguration {
        @Bean
        Clock orderClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private OrderRequestTimeoutService timeout;
    @Autowired private OrderRequestTimeoutJob job;
    @Autowired private PaymentCancellationProcessor refunds;
    @Autowired private OrderQueryApi queries;
    @MockitoBean private PortOnePaymentClient client;
    @MockitoSpyBean private PaymentCancellationApi cancellations;

    private TestFixtures fixtures;
    private long merchantId;
    private long merchantPgId;
    private long schoolId;
    private long memberId;
    private long storeId;
    private long menuId;
    private String customer;
    private String staff;

    @DynamicPropertySource
    static void disableTimeoutScheduler(DynamicPropertyRegistry registry) {
        registry.add("coffeul.order.request-timeout.enabled", () -> "false");
    }

    @BeforeEach
    void setUp() {
        // 공유 Testcontainers DB의 이전 시험 환불이 수동 worker 호출에 섞이지 않게 한다.
        jdbc.update("UPDATE payment_cancel SET next_retry_at=DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 1 DAY) WHERE status='REQUESTED'");
        fixtures = new TestFixtures(jdbc, Clock.fixed(NOW, ZoneId.of("Asia/Seoul")));
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("접수 자동취소-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref,portone_store_id) "
                + "VALUES (?,'INICIS_V2',?,'test-fixture',?)", merchantId, CHANNEL, STORE);
        merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id=?", Long.class, merchantId);
        storeId = fixtures.createStore(merchantId, schoolId, "자동취소 테스트 매장", "OPEN");
        memberId = fixtures.createMemberWithPassword(schoolId, unique + "@test.ac.kr", TEST_PASSWORD, "ACTIVE");
        menuId = fixtures.createMenuItem(storeId, "아메리카노", AMOUNT, false);
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "timeout-" + unique,
                TEST_PASSWORD, "자동취소 직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        customer = "Bearer " + tokens.encode(new AuthUser(memberId, AuthUser.SubjectType.MEMBER,
                AuthUser.Role.CUSTOMER, schoolId, null), Instant.now());
        staff = "Bearer " + tokens.encode(new AuthUser(staffId, AuthUser.SubjectType.STAFF,
                AuthUser.Role.STAFF, null, merchantId), Instant.now());
    }

    @AfterEach
    void keepUnfinishedFixturesOutsideTheNextManualBatch() {
        if (storeId != 0) {
            // 이 클래스가 소유한 합성 주문만 옮긴다. 다른 시험의 현재 시각 주문은 NOW보다 뒤라 검색되지 않는다.
            jdbc.update("UPDATE orders SET placed_at=?,request_deadline_at=? WHERE store_id=? AND status='REQUESTED'",
                    NOW.plusSeconds(86400), NOW.plusSeconds(86580), storeId);
        }
    }

    static Stream<Arguments> cutoffCases() {
        Instant cutoff = NOW.minusSeconds(180);
        return Stream.of(
                Arguments.of("oneMicrosecondBeforeDeadline", cutoff.plusNanos(1000), false),
                Arguments.of("exactDeadline", cutoff, true),
                Arguments.of("oneMicrosecondAfterDeadline", cutoff.minusNanos(1000), true));
    }

    static Stream<Arguments> requestActionCutoffCases() {
        return Stream.of("accept", "cancel", "reject").flatMap(action -> Stream.of(
                Arguments.of(action, 179, false), Arguments.of(action, 180, true),
                Arguments.of(action, 181, true)));
    }

    @ParameterizedTest(name = "{0} at {1}s")
    @MethodSource("requestActionCutoffCases")
    void requestActionsAndCancelableUseTheSameDeadline(String action, int elapsedSeconds, boolean timedOut) throws Exception {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(elapsedSeconds));
        mvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.cancelable").value(!timedOut));

        if (!timedOut) {
            int success = "accept".equals(action) ? 200 : 202;
            compete(orderId, action).andExpect(status().is(success));
            compete(orderId, action).andExpect(status().is(success));
            assertThat(refundCount(orderId)).isEqualTo("accept".equals(action) ? 0 : 1);
            assertThat(timeout.cancelIfOverdue(orderId, NOW.plusSeconds(1))).isFalse();
            return;
        }

        compete(orderId, action).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OD006"))
                .andExpect(jsonPath("$.data.currentStatus").value("REQUESTED"))
                .andExpect(jsonPath("$.data.cancelable").value(false))
                .andExpect(jsonPath("$.data.requestDeadlineAt").exists());
        assertThat(orderStatus(orderId)).isEqualTo("REQUESTED");
        assertThat(refundCount(orderId)).isZero();
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isTrue();
        compete(orderId, action).andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.currentStatus").value("AUTO_CANCELED"));
        assertAutoCanceled(orderId);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cutoffCases")
    void timeoutUsesAnInclusiveThreeMinuteBoundary(String label, Instant placedAt, boolean expected) {
        long orderId = approvedOrder("REQUESTED", placedAt);
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).as(label).isEqualTo(expected);
        assertThat(orderStatus(orderId)).isEqualTo(expected ? "AUTO_CANCELED" : "REQUESTED");
        assertThat(refundCount(orderId)).isEqualTo(expected ? 1 : 0);
        if (expected) {
            assertAutoCanceled(orderId);
        } else {
            assertThat(eventAt(orderId, "auto_canceled_at")).isNull();
        }
        verifyNoInteractions(client);
    }

    @Test
    void batchUsesTheThreeMinuteCutoffAndPreservesYoungerRequests() {
        Instant cutoff = NOW.minusSeconds(180);
        long beforeDeadline = approvedOrder("REQUESTED", cutoff.plusNanos(1000));
        long atDeadline = approvedOrder("REQUESTED", cutoff);
        long afterDeadline = approvedOrder("REQUESTED", cutoff.minusNanos(1000));

        assertThat(job.cancelOverdue(NOW)).isEqualTo(2);
        assertThat(orderStatus(beforeDeadline)).isEqualTo("REQUESTED");
        assertThat(refundCount(beforeDeadline)).isZero();
        assertThat(autoHistoryCount(beforeDeadline)).isZero();
        assertAutoCanceled(atDeadline);
        assertAutoCanceled(afterDeadline);
        verifyNoInteractions(client);
    }

    @Test
    void configurableDeadlinesDriveBoardCancelAndWorkerAtTheSameBoundary() throws Exception {
        long shortOrder = approvedOrder("REQUESTED", NOW.minusSeconds(90));
        Instant longDeadline = NOW.plusSeconds(60);
        long longOrder = approvedOrder("REQUESTED", NOW.minusSeconds(240));
        jdbc.update("UPDATE orders SET request_deadline_at=? WHERE id=?", NOW, shortOrder);
        jdbc.update("UPDATE orders SET request_deadline_at=? WHERE id=?", longDeadline, longOrder);

        mvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[?(@.orderId == " + shortOrder + ")].requestDeadlineAt").value(contains(kst(NOW))))
                .andExpect(jsonPath("$.data.orders[?(@.orderId == " + longOrder + ")].requestDeadlineAt").value(contains(kst(longDeadline))));
        mvc.perform(get("/api/v1/orders/{orderId}", shortOrder).header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.cancelable").value(false));
        mvc.perform(get("/api/v1/orders/{orderId}", longOrder).header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.cancelable").value(true));
        for (String action : List.of("accept", "cancel", "reject")) {
            compete(shortOrder, action).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("OD006"))
                    .andExpect(jsonPath("$.data.requestDeadlineAt").value(NOW.toString()))
                    .andExpect(jsonPath("$.data.cancelable").value(false));
        }

        assertThat(job.cancelOverdue(NOW.minusNanos(1000))).isZero();
        assertThat(job.cancelOverdue(NOW)).isEqualTo(1);
        assertAutoCanceled(shortOrder, NOW, "접수 대기 90초 초과");
        assertThat(orderStatus(longOrder)).isEqualTo("REQUESTED");
        assertThat(refundCount(longOrder)).isZero();
        assertThat(job.cancelOverdue(longDeadline.minusNanos(1000))).isZero();
        assertThat(job.cancelOverdue(longDeadline)).isEqualTo(1);
        assertAutoCanceled(longOrder, longDeadline, "접수 대기 5분 초과");
        verifyNoInteractions(client);
    }

    @Test
    void timeoutMeasuresPlacedAtRatherThanCreationOrPaymentExpiry() {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(179));
        fixtures.setOrderTimes(orderId, NOW.minusSeconds(3600), NOW.minusSeconds(179));
        fixtures.ageOrderExpiresAt(orderId, NOW.minusSeconds(1800));
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isFalse();
        fixtures.setOrderTimes(orderId, NOW.minusSeconds(5), NOW.minusSeconds(180));
        fixtures.ageOrderExpiresAt(orderId, NOW.plusSeconds(3600));
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isTrue();
        assertAutoCanceled(orderId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING_PAYMENT", "EXPIRED", "ACCEPTED", "MAKING", "READY", "COMPLETED", "CANCELED", "REJECTED"})
    void timeoutOnlyTransitionsRequestedOrders(String orderState) {
        long orderId = approvedOrder(orderState, NOW.minusSeconds(3600));
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isFalse();
        assertThat(orderStatus(orderId)).isEqualTo(orderState);
        assertThat(refundCount(orderId)).isZero();
        assertThat(autoHistoryCount(orderId)).isZero();
        verifyNoInteractions(client);
    }

    @Test
    void disabledScheduledEntryDoesNotTouchOverdueOrders() {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        job.scheduledRun();
        assertThat(orderStatus(orderId)).isEqualTo("REQUESTED");
        assertThat(refundCount(orderId)).isZero();
    }

    @Test
    void repeatedAndConcurrentWorkersCreateOneTransitionAndOneRefund() throws Exception {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> timeout.cancelIfOverdue(orderId, NOW));
        }
        assertThat(runConcurrently(tasks).stream().filter(Boolean::booleanValue).count()).isEqualTo(1);
        assertThat(timeout.cancelIfOverdue(orderId, NOW.plusSeconds(180))).isFalse();
        assertAutoCanceled(orderId);
        assertThat(autoHistoryCount(orderId)).isEqualTo(1);
        verifyNoInteractions(client);
    }

    @Test
    void concurrentBatchesDoNotDuplicateTheRefund() throws Exception {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        List<Integer> results = runConcurrently(List.of(() -> job.cancelOverdue(NOW), () -> job.cancelOverdue(NOW)));
        assertThat(results.stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);
        assertThat(job.cancelOverdue(NOW)).isZero();
        assertAutoCanceled(orderId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"accept", "cancel", "reject"})
    void racingCustomerOrStaffActionAndTimeoutCommitOnlyOneOutcome(String action) throws Exception {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        List<Integer> responses = runConcurrently(List.of(
                () -> timeout.cancelIfOverdue(orderId, NOW) ? 200 : 409,
                () -> compete(orderId, action).andReturn().getResponse().getStatus()));
        assertThat(responses).containsExactly(200, 409);
        assertAutoCanceled(orderId);
        assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id=?", orderId)).isEqualTo(1);
    }

    @Test
    void refundPersistenceFailureRollsBackOrderTimeAndHistoryThenAllowsRetry() {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        PaymentCancellationApi target = AopTestUtils.getUltimateTargetObject(cancellations);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new BusinessException(PaymentErrorCode.SETUP_NOT_READY);
        }).when(target).requestOrderRequestTimeout(orderId, AMOUNT, TIMEOUT_REASON);

        assertThatThrownBy(() -> timeout.cancelIfOverdue(orderId, NOW)).isInstanceOf(BusinessException.class);
        assertThat(orderStatus(orderId)).isEqualTo("REQUESTED");
        assertThat(eventAt(orderId, "auto_canceled_at")).isNull();
        assertThat(refundCount(orderId)).isZero();
        assertThat(autoHistoryCount(orderId)).isZero();
        doCallRealMethod().when(target).requestOrderRequestTimeout(orderId, AMOUNT, TIMEOUT_REASON);
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isTrue();
        assertAutoCanceled(orderId);
    }

    @Test
    void batchContinuesAfterOneOrderCannotPersistItsRefund() {
        long failedOrder = approvedOrder("REQUESTED", NOW.minusSeconds(200));
        long nextOrder = approvedOrder("REQUESTED", NOW.minusSeconds(190));
        PaymentCancellationApi target = AopTestUtils.getUltimateTargetObject(cancellations);
        doThrow(new BusinessException(PaymentErrorCode.SETUP_NOT_READY)).when(target)
                .requestOrderRequestTimeout(failedOrder, AMOUNT, TIMEOUT_REASON);

        assertThat(job.cancelOverdue(NOW)).isEqualTo(1);
        assertThat(orderStatus(failedOrder)).isEqualTo("REQUESTED");
        assertThat(eventAt(failedOrder, "auto_canceled_at")).isNull();
        assertThat(refundCount(failedOrder)).isZero();
        assertAutoCanceled(nextOrder);
        doCallRealMethod().when(target).requestOrderRequestTimeout(failedOrder, AMOUNT, TIMEOUT_REASON);
        assertThat(job.cancelOverdue(NOW)).isEqualTo(1);
        assertAutoCanceled(failedOrder);
    }

    @Test
    void batchCursorPassesFailedPagesAndEqualPlacedTimesWithoutStarvingLaterOrders() {
        long firstFailure = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        long secondFailure = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        long thirdOrder = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        long fourthOrder = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        PaymentCancellationApi target = AopTestUtils.getUltimateTargetObject(cancellations);
        doThrow(new BusinessException(PaymentErrorCode.SETUP_NOT_READY)).when(target)
                .requestOrderRequestTimeout(firstFailure, AMOUNT, TIMEOUT_REASON);
        doThrow(new BusinessException(PaymentErrorCode.SETUP_NOT_READY)).when(target)
                .requestOrderRequestTimeout(secondFailure, AMOUNT, TIMEOUT_REASON);

        assertThat(job.cancelOverdue(NOW)).isEqualTo(2);
        assertThat(orderStatus(firstFailure)).isEqualTo("REQUESTED");
        assertThat(orderStatus(secondFailure)).isEqualTo("REQUESTED");
        assertThat(refundCount(firstFailure)).isZero();
        assertThat(refundCount(secondFailure)).isZero();
        assertAutoCanceled(thirdOrder);
        assertAutoCanceled(fourthOrder);
        verify(target, times(1)).requestOrderRequestTimeout(firstFailure, AMOUNT, TIMEOUT_REASON);
        verify(target, times(1)).requestOrderRequestTimeout(secondFailure, AMOUNT, TIMEOUT_REASON);
    }

    @ParameterizedTest
    @ValueSource(strings = {"접수 대기 3분 초과", "접수 대기 5분 초과", "접수 대기 10분 초과"})
    void transientAndPendingProviderResultsRetryWithTheSameIdempotencyKeyUntilSuccess(String persistedReason) {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isTrue();
        // 이전 정책에서 이미 저장된 주문/환불 사유는 재시도 때 새 정책으로 덮어쓰지 않는다.
        jdbc.update("UPDATE payment_cancel c JOIN payment p ON p.id=c.payment_id SET c.cancel_reason=? WHERE p.order_id=?",
                persistedReason, orderId);
        jdbc.update("UPDATE order_status_history SET reason=? WHERE order_id=? AND to_status='AUTO_CANCELED'",
                persistedReason, orderId);
        when(client.cancelFullPayment(any(), anyString(), eq("ADMIN"), eq(persistedReason)))
                .thenAnswer(invocation -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
                })
                .thenReturn(false)
                .thenReturn(true);

        assertThat(refunds.processBatch()).isEqualTo(1);
        assertThat(refundStatus(orderId)).isEqualTo("REQUESTED");
        assertThat(refundError(orderId)).isEqualTo("PY010");
        assertThat(refunds.processBatch()).isZero();
        makeRefundDue(orderId);
        assertThat(refunds.processBatch()).isEqualTo(1);
        assertThat(refundStatus(orderId)).isEqualTo("REQUESTED");
        assertThat(refundError(orderId)).isEqualTo("PG_CANCEL_PENDING");
        makeRefundDue(orderId);
        assertThat(refunds.processBatch()).isEqualTo(1);
        assertThat(refundStatus(orderId)).isEqualTo("SUCCEEDED");
        assertThat(paymentStatus(orderId)).isEqualTo("CANCELED");
        assertThat(orderStatus(orderId)).isEqualTo("AUTO_CANCELED");
        assertThat(count("SELECT c.attempt_count FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?",
                orderId)).isEqualTo(3);
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(client, times(3)).cancelFullPayment(any(), keys.capture(), eq("ADMIN"), eq(persistedReason));
        assertThat(keys.getAllValues()).hasSize(3).allMatch(keys.getValue()::equals);
        assertThat(refundCount(orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT c.cancel_reason FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?",
                String.class, orderId)).isEqualTo(persistedReason);
        assertThat(jdbc.queryForObject("SELECT reason FROM order_status_history WHERE order_id=? AND to_status='AUTO_CANCELED'",
                String.class, orderId)).isEqualTo(persistedReason);
    }

    @Test
    void permanentRefundFailureStaysVisibleWithoutReopeningOrDuplicatingTheOrder() throws Exception {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        timeout.cancelIfOverdue(orderId, NOW);
        when(client.cancelFullPayment(any(), anyString(), eq("ADMIN"), eq(TIMEOUT_REASON)))
                .thenThrow(new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH));
        assertThat(refunds.processBatch()).isEqualTo(1);
        assertThat(refundStatus(orderId)).isEqualTo("FAILED");
        assertThat(refunds.processBatch()).isZero();
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isFalse();
        mvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AUTO_CANCELED"))
                .andExpect(jsonPath("$.data.refundStatus").value("FAILED"));
        assertThat(refundCount(orderId)).isEqualTo(1);
    }

    @Test
    void customerAndStaffQueriesDistinguishAutomaticAndCustomerCancellation() throws Exception {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        long customerCanceled = fixtures.createOrder(memberId, storeId, schoolId, "CANCELED");
        fixtures.setOrderEventTime(customerCanceled, "canceled_at", NOW.minusSeconds(30));
        timeout.cancelIfOverdue(orderId, NOW);

        mvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AUTO_CANCELED"))
                .andExpect(jsonPath("$.data.cancelable").value(false))
                .andExpect(jsonPath("$.data.refundStatus").value("REQUESTED"))
                .andExpect(jsonPath("$.data.timeline.autoCanceledAt").value(kst(NOW)))
                .andExpect(jsonPath("$.data.timeline.canceledAt").doesNotExist());
        mvc.perform(get("/api/v1/orders?filter=ACTIVE").header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").isEmpty());
        mvc.perform(get("/api/v1/orders?filter=HISTORY").header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content.length()").value(2));
        mvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.orders").isEmpty());
        mvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId)
                        .param("date", "2026-01-01").header("Authorization", staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.autoCanceled").value(1))
                .andExpect(jsonPath("$.data.summary.canceled").value(1))
                .andExpect(jsonPath("$.data.summary.rejected").value(0))
                .andExpect(jsonPath("$.data.summary.inProgress").value(0))
                .andExpect(jsonPath("$.data.orders[?(@.status == 'AUTO_CANCELED')].autoCanceledAt").value(contains(kst(NOW))))
                .andExpect(jsonPath("$.data.orders[?(@.status == 'AUTO_CANCELED')].processedAt").value(contains(kst(NOW))));
        mvc.perform(get("/api/v1/staff/orders/{orderId}", orderId).header("Authorization", staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AUTO_CANCELED"))
                .andExpect(jsonPath("$.data.timeline.autoCanceledAt").value(kst(NOW)))
                .andExpect(jsonPath("$.data.refundStatus").value("REQUESTED"))
                .andExpect(jsonPath("$.data.history[0].actorType").value("SYSTEM"))
                .andExpect(jsonPath("$.data.history[0].toStatus").value("AUTO_CANCELED"))
                .andExpect(jsonPath("$.data.history[0].reason").value(TIMEOUT_REASON));
    }

    @Test
    void automaticCancellationReleasesActiveOrderAndWithdrawalBlocking() throws Exception {
        long orderId = approvedOrder("REQUESTED", NOW.minusSeconds(180));
        assertThat(queries.countActiveOrders(memberId)).isEqualTo(1);
        withdraw().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("U005"));
        assertThat(timeout.cancelIfOverdue(orderId, NOW)).isTrue();
        assertThat(queries.countActiveOrders(memberId)).isZero();
        withdraw().andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id=?", String.class, memberId)).isEqualTo("WITHDRAWN");
        assertThat(refundStatus(orderId)).isEqualTo("REQUESTED");
    }

    private long approvedOrder(String orderState, Instant placedAt) {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, orderState);
        if (!"PENDING_PAYMENT".equals(orderState) && !"EXPIRED".equals(orderState)) {
            fixtures.setOrderTimes(orderId, placedAt, placedAt);
        }
        if ("PENDING_PAYMENT".equals(orderState)) {
            fixtures.ageOrderExpiresAt(orderId, Instant.now().plusSeconds(3600));
        }
        fixtures.createOrderLine(orderId, menuId, "아메리카노", AMOUNT, 1);
        String reference = "timeout-test-" + UUID.randomUUID();
        jdbc.update("INSERT INTO payment (order_id,store_id,merchant_pg_id,pg_provider,attempt_no,pg_order_id,payment_key,"
                        + "amount,status,approved_at,confirm_idempotency_key,portone_store_id,portone_channel_key) "
                        + "VALUES (?,?,?,'INICIS_V2',1,?,?,?,'APPROVED',?,?,?,?)",
                orderId, storeId, merchantPgId, reference, "test-transaction-" + UUID.randomUUID(), AMOUNT,
                NOW.minusSeconds(181), UUID.randomUUID().toString(), STORE, CHANNEL);
        return orderId;
    }

    private void assertAutoCanceled(long orderId) {
        assertAutoCanceled(orderId, NOW, TIMEOUT_REASON);
    }

    private void assertAutoCanceled(long orderId, Instant canceledAt, String reason) {
        assertThat(orderStatus(orderId)).isEqualTo("AUTO_CANCELED");
        assertThat(eventAt(orderId, "auto_canceled_at")).isEqualTo(canceledAt);
        assertThat(eventAt(orderId, "canceled_at")).isNull();
        assertThat(refundCount(orderId)).isEqualTo(1);
        assertThat(autoHistoryCount(orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT c.requested_by_type FROM payment_cancel c JOIN payment p ON p.id=c.payment_id "
                + "WHERE p.order_id=?", String.class, orderId)).isEqualTo("SYSTEM");
        assertThat(jdbc.queryForObject("SELECT c.cancel_amount FROM payment_cancel c JOIN payment p ON p.id=c.payment_id "
                + "WHERE p.order_id=?", Integer.class, orderId)).isEqualTo(AMOUNT);
        assertThat(jdbc.queryForObject("SELECT reason FROM order_status_history WHERE order_id=? AND to_status='AUTO_CANCELED'",
                String.class, orderId)).isEqualTo(reason);
        assertThat(jdbc.queryForObject("SELECT c.cancel_reason FROM payment_cancel c JOIN payment p ON p.id=c.payment_id "
                + "WHERE p.order_id=?", String.class, orderId)).isEqualTo(reason);
    }

    private ResultActions compete(long orderId, String action) throws Exception {
        if ("cancel".equals(action)) {
            return mvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId).header("Authorization", customer)
                    .contentType(MediaType.APPLICATION_JSON).content("{}"));
        }
        if ("reject".equals(action)) {
            return mvc.perform(post("/api/v1/staff/orders/{orderId}/reject", orderId).header("Authorization", staff)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"reasonCode\":\"SOLD_OUT\"}"));
        }
        return mvc.perform(post("/api/v1/staff/orders/{orderId}/accept", orderId).header("Authorization", staff));
    }

    private <T> List<T> runConcurrently(List<Callable<T>> operations) throws Exception {
        var ready = new CountDownLatch(operations.size());
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(operations.size())) {
            var futures = operations.stream().map(operation -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("경합 시작 대기 시간 초과");
                }
                return operation.call();
            })).toList();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<T> results = new ArrayList<>();
            for (var future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private ResultActions withdraw() throws Exception {
        return mvc.perform(delete("/api/v1/members/me").header("Authorization", customer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + TEST_PASSWORD + "\"}"));
    }

    private void makeRefundDue(long orderId) {
        jdbc.update("UPDATE payment_cancel c JOIN payment p ON p.id=c.payment_id SET c.next_retry_at=? "
                + "WHERE p.order_id=?", Instant.now().minusSeconds(1), orderId);
    }

    private String orderStatus(long orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, orderId);
    }

    private String paymentStatus(long orderId) {
        return jdbc.queryForObject("SELECT status FROM payment WHERE order_id=?", String.class, orderId);
    }

    private String refundStatus(long orderId) {
        return jdbc.queryForObject("SELECT c.status FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?",
                String.class, orderId);
    }

    private String refundError(long orderId) {
        return jdbc.queryForObject("SELECT c.last_error_code FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?",
                String.class, orderId);
    }

    private int refundCount(long orderId) {
        return count("SELECT COUNT(*) FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?", orderId);
    }

    private int autoHistoryCount(long orderId) {
        return count("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='AUTO_CANCELED'", orderId);
    }

    private int count(String sql, long orderId) {
        return jdbc.queryForObject(sql, Integer.class, orderId);
    }

    private Instant eventAt(long orderId, String column) {
        if (!"auto_canceled_at".equals(column) && !"canceled_at".equals(column)) {
            throw new IllegalArgumentException("허용하지 않는 이벤트 컬럼: " + column);
        }
        Timestamp at = jdbc.queryForObject("SELECT " + column + " FROM orders WHERE id=?", Timestamp.class, orderId);
        return at == null ? null : at.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private String kst(Instant at) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.atZone(ZoneId.of("Asia/Seoul")).toOffsetDateTime());
    }
}
