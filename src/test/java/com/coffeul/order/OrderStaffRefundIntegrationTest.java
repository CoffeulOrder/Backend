package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.common.error.BusinessException;
import com.coffeul.order.api.OrderQueryApi;
import com.coffeul.order.api.OrderRefundedEvent;
import com.coffeul.order.application.OrderRequestTimeoutService;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.api.StaffRefundApi;
import com.coffeul.payment.application.PaymentCancellationProcessor;
import com.coffeul.payment.infrastructure.PaymentCancellationRepository;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 직원 환불 HTTP 계약·영속 금액·동시성·worker 트랜잭션을 실제 MySQL과 모의 PG로 검증한다. */
@ActiveProfiles("dev")
@TestPropertySource(properties = {"coffeul.payment.gateway=portone", "coffeul.payment.cancel.batch-size=100"})
@RecordApplicationEvents
class OrderStaffRefundIntegrationTest extends AbstractIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-01-04T03:00:00Z");
    private static final int AMOUNT = 10000;
    private static final String STORE = "store-staff-refund-test";
    private static final String CHANNEL = "channel-staff-refund-test";
    private static final String REASON = "음료 품질 문제";
    private static final String MEMO = "고객과 금액 확인 완료";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private PaymentCancellationProcessor processor;
    @Autowired private OrderRequestTimeoutService timeout;
    @Autowired private OrderQueryApi queries;
    @MockitoBean private PortOnePaymentClient client;
    @MockitoBean private Clock clock;
    @MockitoSpyBean private StaffRefundApi refundApi;
    @MockitoSpyBean private PaymentCancellationRepository cancellationRepository;

    private final AtomicReference<Instant> currentTime = new AtomicReference<>(NOW);
    private TestFixtures fixtures;
    private long schoolId;
    private long merchantId;
    private long merchantPgId;
    private long storeId;
    private long otherStoreId;
    private long memberId;
    private long menuId;
    private long staffId;
    private long ownerId;
    private String staff;
    private String owner;
    private String customer;

    @BeforeEach
    void setUp() {
        currentTime.set(NOW);
        when(clock.instant()).thenAnswer(invocation -> currentTime.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        restorePolicy();
        // 공유 Testcontainers DB의 이전 시험 환불은 수동 worker 호출에서 제외한다.
        jdbc.update("UPDATE payment_cancel SET next_retry_at=DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 1 DAY) WHERE status='REQUESTED'");
        fixtures = new TestFixtures(jdbc, Clock.fixed(NOW, ZoneId.of("Asia/Seoul")));
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("직원 환불-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE), new BigDecimal("0.0300"));
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref,portone_store_id) "
                + "VALUES (?,'INICIS_V2',?,'test-fixture',?)", merchantId, CHANNEL, STORE);
        merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id=?", Long.class, merchantId);
        storeId = fixtures.createStore(merchantId, schoolId, "직원 환불 매장", "OPEN");
        otherStoreId = fixtures.createStore(merchantId, schoolId, "동일 사업자 다른 매장", "OPEN");
        memberId = fixtures.createMember(schoolId, unique + "@test.ac.kr", "ACTIVE");
        menuId = fixtures.createMenuItem(storeId, "테스트 메뉴", AMOUNT, false);
        staffId = fixtures.createStaffAccount(merchantId, "STAFF", "refund-staff-" + unique,
                "testPassword123!", "환불 직원", "ACTIVE");
        ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "refund-owner-" + unique,
                "testPassword123!", "환불 사장님", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        staff = staffToken(staffId, merchantId, AuthUser.Role.STAFF);
        owner = staffToken(ownerId, merchantId, AuthUser.Role.OWNER);
        customer = "Bearer " + tokens.encode(new AuthUser(memberId, AuthUser.SubjectType.MEMBER,
                AuthUser.Role.CUSTOMER, schoolId, null), Instant.now());
    }

    @AfterEach
    void restoreSharedPolicyForOtherTestClasses() {
        restorePolicy();
    }

    @Test
    void initialSummaryUsesPersistedReadyTimeForTheDeadlineAndKeepsApprovalTimeAndPrincipal() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(3600));
        inspect(order.id(), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(order.id()))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.approvedAt").value(kst(order.approvedAt())))
                .andExpect(jsonPath("$.data.readyAt").value(kst(order.readyAt())))
                .andExpect(jsonPath("$.data.policyHours").value(72))
                .andExpect(jsonPath("$.data.refundableUntil").value(kst(order.readyAt().plus(Duration.ofHours(72)))))
                .andExpect(jsonPath("$.data.totalAmount").value(AMOUNT))
                .andExpect(jsonPath("$.data.refundedAmount").value(0))
                .andExpect(jsonPath("$.data.pendingAmount").value(0))
                .andExpect(jsonPath("$.data.remainingAmount").value(AMOUNT))
                .andExpect(jsonPath("$.data.canRefund").value(true))
                .andExpect(jsonPath("$.data.hasFailedRefund").value(false));
        verifyNoInteractions(client);
        assertThat(order.approvedAt()).isBefore(order.readyAt());
    }

    static Stream<Arguments> refundWindowCases() {
        Instant cutoff = NOW.minus(Duration.ofHours(72));
        return Stream.of(Arguments.of(cutoff.plusNanos(1000), true), Arguments.of(cutoff, true),
                Arguments.of(cutoff.minusNanos(1000), false));
    }

    @ParameterizedTest
    @MethodSource("refundWindowCases")
    void refundWindowIncludesTheExactSeventyTwoHourBoundaryFromReadyTime(Instant readyAt, boolean allowed) throws Exception {
        PaidOrder order = paidOrder("COMPLETED", readyAt);
        inspect(order.id(), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.readyAt").value(kst(readyAt)))
                .andExpect(jsonPath("$.data.refundableUntil").value(kst(readyAt.plus(Duration.ofHours(72)))))
                .andExpect(jsonPath("$.data.canRefund").value(allowed));
        var response = request(order.id(), UUID.randomUUID().toString(), 1000, REASON, MEMO, staff);
        if (allowed) {
            response.andExpect(status().isAccepted());
        } else {
            response.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY015"));
        }
        assertThat(refundCount(order.id())).isEqualTo(allowed ? 1 : 0);
    }

    @Test
    void aRecentReadyTimeAllowsRefundEvenWhenApprovalAndCreationAreOld() throws Exception {
        PaidOrder recent = paidOrder("COMPLETED", NOW.minus(Duration.ofHours(120)), NOW.minusSeconds(3600));
        jdbc.update("UPDATE orders SET created_at=? WHERE id=?", NOW.minus(Duration.ofDays(10)), recent.id());
        inspect(recent.id(), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedAt").value(kst(recent.approvedAt())))
                .andExpect(jsonPath("$.data.readyAt").value(kst(recent.readyAt())))
                .andExpect(jsonPath("$.data.refundableUntil").value(kst(recent.readyAt().plus(Duration.ofHours(72)))))
                .andExpect(jsonPath("$.data.canRefund").value(true));
        request(recent.id(), newKey(), 1000, REASON, null, staff).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.summary.readyAt").value(kst(recent.readyAt())));
    }

    @Test
    void anExpiredReadyTimeRejectsRefundEvenWhenApprovalAndCompletionAreRecent() throws Exception {
        PaidOrder expired = paidOrder("COMPLETED", NOW.minusSeconds(3600), NOW.minus(Duration.ofHours(73)));
        jdbc.update("UPDATE orders SET completed_at=? WHERE id=?", NOW.minusSeconds(30), expired.id());
        inspect(expired.id(), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedAt").value(kst(expired.approvedAt())))
                .andExpect(jsonPath("$.data.readyAt").value(kst(expired.readyAt())))
                .andExpect(jsonPath("$.data.canRefund").value(false));
        request(expired.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY015"));
        assertThat(refundCount(expired.id())).isZero();
        verifyNoInteractions(client);
    }

    static Stream<Arguments> unavailableReadyTimes() {
        return Stream.of(Arguments.of((Object) null), Arguments.of(NOW.plusNanos(1000)));
    }

    @ParameterizedTest
    @MethodSource("unavailableReadyTimes")
    void missingOrFutureReadyTimeCannotFallBackToApprovalCompletionOrClientFields(Instant readyAt) throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(3600), readyAt);
        inspect(order.id(), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedAt").value(kst(order.approvedAt())))
                .andExpect(jsonPath("$.data.refundableUntil").doesNotExist())
                .andExpect(jsonPath("$.data.canRefund").value(false));
        Map<String, Object> forged = new LinkedHashMap<>(body(1000, REASON, null));
        forged.put("readyAt", NOW.minusSeconds(60).toString());
        forged.put("completedAt", NOW.minusSeconds(30).toString());
        forged.put("approvedAt", NOW.minusSeconds(3600).toString());
        forged.put("refundableUntil", NOW.plus(Duration.ofHours(72)).toString());
        rawRequest(order.id(), newKey(), mapper.writeValueAsString(forged), staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY020"));
        assertThat(refundCount(order.id())).isZero();
        verifyNoInteractions(client);
    }

    @Test
    void policyRowChangesApplyImmediatelyWithoutRestart() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minus(Duration.ofHours(49)));
        inspect(order.id(), staff).andExpect(status().isOk()).andExpect(jsonPath("$.data.canRefund").value(true));
        jdbc.update("UPDATE payment_refund_policy SET refund_window_hours=48 WHERE policy_key='STAFF_REFUND'");
        inspect(order.id(), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.policyHours").value(48))
                .andExpect(jsonPath("$.data.refundableUntil").value(kst(order.readyAt().plus(Duration.ofHours(48)))))
                .andExpect(jsonPath("$.data.canRefund").value(false));
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY015"));
        jdbc.update("UPDATE payment_refund_policy SET refund_window_hours=96 WHERE policy_key='STAFF_REFUND'");
        request(order.id(), newKey(), 1000, REASON, null, staff).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.summary.refundableUntil").value(kst(order.readyAt().plus(Duration.ofHours(96)))));
        assertThat(jdbc.queryForObject("SELECT policy_hours_snapshot FROM payment_cancel WHERE payment_id=?", Integer.class,
                order.paymentId())).isEqualTo(96);
    }

    @Test
    void absentPolicyFailsExplicitlyWithoutCreatingRefund() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        jdbc.update("DELETE FROM payment_refund_policy WHERE policy_key='STAFF_REFUND'");
        inspect(order.id(), staff).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PY019"));
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PY019"));
        assertThat(refundCount(order.id())).isZero();
    }

    @Test
    void repeatedPartialRefundsAccumulateThenFinishAsFullyRefunded(ApplicationEvents events) throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(3600));
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
        String firstKey = newKey();
        request(order.id(), firstKey, 3000, REASON, MEMO, staff).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.refundStatus").value("REQUESTED"))
                .andExpect(jsonPath("$.data.summary.pendingAmount").value(3000))
                .andExpect(jsonPath("$.data.summary.remainingAmount").value(7000));
        assertThat(orderStatus(order.id())).isEqualTo("COMPLETED");
        assertThat(processor.processBatch()).isEqualTo(1);
        assertSummary(order.id(), "PARTIALLY_REFUNDED", 3000, 0, 7000, true);
        assertThat(paymentStatus(order.id())).isEqualTo("APPROVED");
        request(order.id(), newKey(), 2000, "추가 환불", null, staff).andExpect(status().isAccepted());
        assertThat(processor.processBatch()).isEqualTo(1);
        assertSummary(order.id(), "PARTIALLY_REFUNDED", 5000, 0, 5000, true);
        String lastKey = newKey();
        request(order.id(), lastKey, 5000, "잔액 환불", null, staff).andExpect(status().isAccepted());
        assertThat(events.stream(OrderRefundedEvent.class)).isEmpty();
        assertThat(processor.processBatch()).isEqualTo(1);
        assertSummary(order.id(), "REFUNDED", AMOUNT, 0, 0, false);
        assertThat(paymentStatus(order.id())).isEqualTo("CANCELED");
        assertThat(refundCount(order.id())).isEqualTo(3);
        verify(client).cancelAmount(any(), anyString(), eq(3000), eq(10000));
        verify(client).cancelAmount(any(), anyString(), eq(2000), eq(7000));
        verify(client).cancelAmount(any(), anyString(), eq(5000), eq(5000));
        request(order.id(), lastKey, 5000, "잔액 환불", null, staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"));
        request(order.id(), newKey(), 1, "신규 환불", null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD006"));
        assertThat(events.stream(OrderRefundedEvent.class))
                .containsExactly(new OrderRefundedEvent(order.id(), memberId, AMOUNT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "UNCLAIMED"})
    void completedAndCleanedUpOrdersCanBeRefundedInFull(String initialState) throws Exception {
        PaidOrder order = refundableOrder(initialState);
        when(client.cancelAmount(any(), anyString(), eq(AMOUNT), eq(AMOUNT))).thenReturn(true);
        request(order.id(), newKey(), AMOUNT, REASON, null, owner).andExpect(status().isAccepted());
        assertThat(orderStatus(order.id())).isEqualTo(initialState);
        assertThat(processor.processBatch()).isEqualTo(1);
        assertSummary(order.id(), "REFUNDED", AMOUNT, 0, 0, false);
        assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='REFUNDED'", order.id()))
                .isEqualTo(1);
    }

    @Test
    void adminWebCancellationRefundsTheRemainingBalanceAfterPgConfirmationAndReplays() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = newKey();
        String admin = adminAuthorization();
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
        request(order.id(), key, 3000, REASON, MEMO, staff).andExpect(status().isAccepted());
        assertThat(processor.processBatch()).isEqualTo(1);
        mvc.perform(get(adminCancelPath(order.id())).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.remainingAmount").value(7000));
        inspect(order.id(), admin).andExpect(status().isForbidden());

        long refundId = data(adminCancel(order.id(), key, REASON, admin).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.amount").value(7000))
                .andExpect(jsonPath("$.data.refundStatus").value("REQUESTED"))).path("refundId").asLong();
        assertThat(orderStatus(order.id())).isEqualTo("PARTIALLY_REFUNDED");
        adminCancel(order.id(), key, REASON, admin).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.refundId").value(refundId));
        adminCancel(order.id(), key, "변경된 사유", admin)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY018"));
        adminCancel(order.id(), newKey(), REASON, owner)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY016"));

        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo("REFUNDED");
        adminCancel(order.id(), key, REASON, admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.refundId").value(refundId))
                .andExpect(jsonPath("$.data.amount").value(7000));
        assertThat(refundCount(order.id())).isEqualTo(2);
        verify(client, times(1)).cancelAmount(any(), anyString(), eq(7000), eq(7000));
    }

    @Test
    void adminWebCancellationAcceptsStoreOwnerAndAssignedStaffAndChecksScope() throws Exception {
        PaidOrder assigned = refundableOrder("UNCLAIMED");
        PaidOrder other = paidOrder("COMPLETED", NOW.minusSeconds(60), otherStoreId);
        adminCancel(assigned.id(), newKey(), REASON, customer).andExpect(status().isForbidden());
        adminCancel(other.id(), newKey(), REASON, staff)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        adminCancel(other.id(), newKey(), REASON, owner).andExpect(status().isAccepted());
        adminCancel(assigned.id(), newKey(), REASON, staff).andExpect(status().isAccepted());
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "ACCEPTED", "MAKING", "READY"})
    void adminWebCancellationUsesTheSameEligibleStatesAsTheStaffApp(String state) throws Exception {
        PaidOrder order = paidOrder(state, NOW.minusSeconds(60));
        adminCancel(order.id(), newKey(), REASON, adminAuthorization())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD006"));
        assertThat(refundCount(order.id())).isZero();
    }

    @Test
    void adminWebCancellationIncludesTheBoundaryAndRejectsStaleOperators() throws Exception {
        Instant boundary = NOW.minus(Duration.ofHours(72));
        PaidOrder inside = paidOrder("COMPLETED", boundary);
        PaidOrder past = paidOrder("COMPLETED", boundary.minusNanos(1000));
        String admin = adminAuthorization();
        adminCancel(past.id(), newKey(), REASON, admin)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY015"));
        jdbc.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", ownerId);
        adminCancel(inside.id(), newKey(), REASON, owner).andExpect(status().isForbidden());
        adminCancel(inside.id(), newKey(), REASON, admin).andExpect(status().isAccepted());
    }

    @Test
    void adminWebCancellationReservesOneRefundDuringConcurrentRequestsAndPendingPg() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String admin = adminAuthorization();
        List<MvcResult> results = runConcurrently(List.of(
                () -> adminCancel(order.id(), newKey(), REASON, admin).andReturn(),
                () -> adminCancel(order.id(), newKey(), REASON, owner).andReturn()));
        assertThat(results.stream().map(result -> result.getResponse().getStatus()).toList())
                .containsExactlyInAnyOrder(202, 409);
        assertThat(refundCount(order.id())).isEqualTo(1);

        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(false).thenReturn(true);
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo("COMPLETED");
        assertThat(latestRefundStatus(order.id())).isEqualTo("REQUESTED");
        assertThat(refundCount(order.id())).isEqualTo(1);
        makeRefundDue(order.id());
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo("REFUNDED");
        assertThat(latestRefundStatus(order.id())).isEqualTo("SUCCEEDED");
    }

    private String adminAuthorization() {
        long id = fixtures.createStaffAccount(null, "ADMIN", "admin-cancel-" + UUID.randomUUID(),
                "testPassword123!", "운영자", "ACTIVE");
        return "Bearer " + tokens.encode(new AuthUser(id, AuthUser.SubjectType.STAFF,
                AuthUser.Role.ADMIN, null, null), Instant.now());
    }

    private ResultActions adminCancel(long orderId, String key, String reason, String authorization) throws Exception {
        return mvc.perform(post(adminCancelPath(orderId))
                .header("Authorization", authorization).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("reason", reason))));
    }

    private String adminCancelPath(long orderId) {
        return "/api/v1/admin/orders/" + orderId + "/cancel";
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNCLAIMED", "PARTIALLY_REFUNDED"})
    void previouslyPaidOrdersStillResumeAsViewOrderAfterCleanupOrPartialRefund(String state) throws Exception {
        PaidOrder order = refundableOrder("PARTIALLY_REFUNDED".equals(state) ? "COMPLETED" : state);
        if ("PARTIALLY_REFUNDED".equals(state)) {
            when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
            request(order.id(), newKey(), 1000, REASON, null, staff).andExpect(status().isAccepted());
            assertThat(processor.processBatch()).isEqualTo(1);
        }
        clearInvocations(client);
        mvc.perform(post("/api/v1/orders/{orderId}/payment-attempts", order.id()).header("Authorization", customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(order.id()))
                .andExpect(jsonPath("$.data.status").value(state))
                .andExpect(jsonPath("$.data.action").value("VIEW_ORDER"))
                .andExpect(jsonPath("$.data.payment").doesNotExist());
        verifyNoInteractions(client);
    }

    @Test
    void pendingRefundBlocksNewKeysButAllowsAnIdenticalReplay() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = newKey();
        long refundId = data(request(order.id(), key, 4000, REASON, MEMO, staff).andExpect(status().isAccepted()))
                .path("refundId").asLong();
        request(order.id(), key, 4000, REASON, MEMO, staff).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.refundId").value(refundId));
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY016"));
        inspect(order.id(), staff).andExpect(status().isOk()).andExpect(jsonPath("$.data.canRefund").value(false));
        assertThat(refundCount(order.id())).isEqualTo(1);
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @ValueSource(strings = {"amount", "reason", "customerMemo"})
    void reusingAKeyWithDifferentContentsReturnsConflict(String changedField) throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = newKey();
        request(order.id(), key, 3000, REASON, MEMO, staff).andExpect(status().isAccepted());
        request(order.id(), key, "amount".equals(changedField) ? 3001 : 3000,
                "reason".equals(changedField) ? "다른 사유" : REASON,
                "customerMemo".equals(changedField) ? "다른 메모" : MEMO, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY018"));
        assertThat(refundCount(order.id())).isEqualTo(1);
    }

    @Test
    void clientKeysAreScopedToEachPaymentAndProviderKeysAreSeparate() throws Exception {
        PaidOrder first = paidOrder("COMPLETED", NOW.minusSeconds(60));
        PaidOrder second = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = "same-client-key";
        request(first.id(), key, 1000, REASON, null, staff).andExpect(status().isAccepted());
        request(second.id(), key, 1000, REASON, null, staff).andExpect(status().isAccepted());
        List<String> providerKeys = jdbc.queryForList("SELECT idempotency_key FROM payment_cancel WHERE payment_id IN (?,?)",
                String.class, first.paymentId(), second.paymentId());
        assertThat(providerKeys).hasSize(2).doesNotHaveDuplicates().doesNotContain(key);
    }

    @Test
    void replayWorksAfterTheWindowClosesAndDoesNotCreateAnotherRequest() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minus(Duration.ofHours(72)).plusSeconds(1));
        String key = newKey();
        long refundId = data(request(order.id(), key, 1000, REASON, MEMO, staff).andExpect(status().isAccepted()))
                .path("refundId").asLong();
        currentTime.set(NOW.plusSeconds(2));
        request(order.id(), key, 1000, REASON, MEMO, staff).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.refundId").value(refundId));
        assertThat(refundCount(order.id())).isEqualTo(1);
    }

    @Test
    void anAcceptedRefundCanRetryAndSucceedAfterTheWindowCloses() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minus(Duration.ofHours(72)).plusSeconds(1));
        String key = newKey();
        request(order.id(), key, 3000, REASON, null, staff).andExpect(status().isAccepted());
        currentTime.set(NOW.plusSeconds(2));
        when(client.cancelAmount(any(), anyString(), eq(3000), eq(AMOUNT)))
                .thenThrow(new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE)).thenReturn(true);
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(latestRefundStatus(order.id())).isEqualTo("REQUESTED");
        assertThat(processor.processBatch()).isZero();
        makeRefundDue(order.id());
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo("PARTIALLY_REFUNDED");
        request(order.id(), key, 3000, REASON, null, staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"));
        inspect(order.id(), staff).andExpect(status().isOk()).andExpect(jsonPath("$.data.canRefund").value(false));
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(client, times(2)).cancelAmount(any(), keys.capture(), eq(3000), eq(AMOUNT));
        assertThat(keys.getAllValues()).containsExactly(keys.getValue(), keys.getValue());
    }

    @ParameterizedTest
    @MethodSource("unavailableReadyTimes")
    void aPersistedRefundStillReplaysAndRetriesWhenReadyTimeBecomesUnavailable(Instant readyAt) throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = newKey();
        long refundId = data(request(order.id(), key, 3000, REASON, MEMO, staff).andExpect(status().isAccepted()))
                .path("refundId").asLong();
        jdbc.update("UPDATE orders SET ready_at=? WHERE id=?", readyAt, order.id());

        request(order.id(), key, 3000, REASON, MEMO, staff).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.refundId").value(refundId))
                .andExpect(jsonPath("$.data.summary.canRefund").value(false))
                .andExpect(jsonPath("$.data.summary.refundableUntil").doesNotExist());
        when(client.cancelAmount(any(), anyString(), eq(3000), eq(AMOUNT)))
                .thenThrow(new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE)).thenReturn(true);
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(latestRefundStatus(order.id())).isEqualTo("REQUESTED");
        makeRefundDue(order.id());
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo("PARTIALLY_REFUNDED");

        request(order.id(), key, 3000, REASON, MEMO, staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refundId").value(refundId))
                .andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.summary.canRefund").value(false))
                .andExpect(jsonPath("$.data.summary.refundableUntil").doesNotExist());
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY020"));
        assertThat(refundCount(order.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT policy_hours_snapshot FROM payment_cancel WHERE id=?", Integer.class, refundId))
                .isEqualTo(72);
        assertThat(jdbc.queryForObject("SELECT pg_remaining_amount FROM payment_cancel WHERE id=?", Integer.class, refundId))
                .isEqualTo(AMOUNT);
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(client, times(2)).cancelAmount(any(), keys.capture(), eq(3000), eq(AMOUNT));
        assertThat(keys.getAllValues()).containsExactly(keys.getValue(), keys.getValue());
    }

    @Test
    void aFailedRefundRequiresReviewAndCannotBeBypassedWithANewKey() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = newKey();
        request(order.id(), key, 3000, REASON, null, staff).andExpect(status().isAccepted());
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt()))
                .thenThrow(new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH));
        assertThat(processor.processBatch()).isEqualTo(1);
        inspect(order.id(), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasFailedRefund").value(true))
                .andExpect(jsonPath("$.data.canRefund").value(false));
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY017"));
        request(order.id(), key, 3000, REASON, null, staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refundStatus").value("FAILED"));
        assertThat(processor.processBatch()).isZero();
        assertThat(orderStatus(order.id())).isEqualTo("COMPLETED");
        assertThat(refundCount(order.id())).isEqualTo(1);
    }

    @Test
    void cumulativeRefundsCannotExceedTheOriginalPrincipal() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
        request(order.id(), newKey(), 3000, REASON, null, staff).andExpect(status().isAccepted());
        processor.processBatch();
        request(order.id(), newKey(), 7001, REASON, null, staff)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PY014"));
        assertThat(refundCount(order.id())).isEqualTo(1);
        assertSummary(order.id(), "PARTIALLY_REFUNDED", 3000, 0, 7000, true);
    }

    @Test
    void arbitraryReasonAndCustomerMemoAreSeparateFromRemovedOrderRequestMemo() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        jdbc.update("UPDATE orders SET request_memo=? WHERE id=?", "보존된 과거 주문 요청사항", order.id());
        String reason = "기타 직접 입력: 고객과 협의한 환불";
        request(order.id(), newKey(), 3000, reason, MEMO, staff).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.reason").value(reason))
                .andExpect(jsonPath("$.data.customerMemo").value(MEMO));
        for (String path : List.of("/api/v1/orders/", "/api/v1/staff/orders/")) {
            mvc.perform(get(path + order.id()).header("Authorization", path.contains("/staff/") ? staff : customer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.refundStatus").value("REQUESTED"))
                    .andExpect(jsonPath("$.data.refund.reason").value(reason))
                    .andExpect(jsonPath("$.data.refund.customerMemo").value(MEMO))
                    .andExpect(jsonPath("$.data.refund.pendingAmount").value(3000))
                    .andExpect(jsonPath("$.data.refund.remainingAmount").value(7000))
                    .andExpect(jsonPath("$.data.requestMemo").doesNotExist());
        }
        assertThat(jdbc.queryForObject("SELECT request_memo FROM orders WHERE id=?", String.class, order.id()))
                .isEqualTo("보존된 과거 주문 요청사항");
    }

    @Test
    void successfulPartialAndFullRefundsAppearAsTerminalInCustomerAndStaffViews() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
        request(order.id(), newKey(), 3000, REASON, MEMO, staff).andExpect(status().isAccepted());
        processor.processBatch();
        assertTerminalViews(order.id(), "PARTIALLY_REFUNDED", 3000, 7000);
        request(order.id(), newKey(), 7000, "잔액 환불", MEMO, staff).andExpect(status().isAccepted());
        processor.processBatch();
        assertTerminalViews(order.id(), "REFUNDED", AMOUNT, 0);
    }

    @Test
    void maximumLengthReasonMemoAndKeyAreAccepted() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        request(order.id(), "a".repeat(64), 1000, "가".repeat(200), "나".repeat(200), staff)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.reason").value("가".repeat(200)))
                .andExpect(jsonPath("$.data.customerMemo").value("나".repeat(200)));
    }

    static Stream<String> invalidRefundBodies() {
        return Stream.of("{}", "{\"amount\":0,\"reason\":\"사유\"}",
                "{\"amount\":-1,\"reason\":\"사유\"}", "{\"amount\":1.5,\"reason\":\"사유\"}",
                "{\"amount\":2147483648,\"reason\":\"사유\"}", "{\"amount\":true,\"reason\":\"사유\"}",
                "{\"amount\":1000,\"reason\":null}", "{\"amount\":1000,\"reason\":\"   \"}",
                "{\"amount\":1000,\"reason\":\"" + "가".repeat(201) + "\"}",
                "{\"amount\":1000,\"reason\":\"사유\",\"customerMemo\":\"" + "나".repeat(201) + "\"}",
                "{\"amount\":");
    }

    @ParameterizedTest
    @MethodSource("invalidRefundBodies")
    void malformedOrOutOfContractInputDoesNotPersistRefunds(String body) throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        rawRequest(order.id(), newKey(), body, staff).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
        assertThat(refundCount(order.id())).isZero();
    }

    static Stream<String> invalidClientKeys() {
        return Stream.of(null, "", " ", "bad/key", "한글키", "a".repeat(65));
    }

    @ParameterizedTest
    @MethodSource("invalidClientKeys")
    void invalidOrMissingIdempotencyKeysDoNotPersistRefunds(String key) throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        request(order.id(), key, 1000, REASON, null, staff).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
        assertThat(refundCount(order.id())).isZero();
    }

    @Test
    void callerCannotOverrideStoredPrincipalReadyTimeOrRefundDeadline() throws Exception {
        PaidOrder recent = paidOrder("COMPLETED", NOW.minusSeconds(60));
        Map<String, Object> forgedPrincipal = new LinkedHashMap<>(body(AMOUNT + 1, REASON, null));
        forgedPrincipal.put("totalAmount", AMOUNT * 100);
        rawRequest(recent.id(), newKey(), mapper.writeValueAsString(forgedPrincipal), staff)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PY014"));
        PaidOrder expired = paidOrder("COMPLETED", NOW.minus(Duration.ofHours(73)));
        Map<String, Object> forgedTime = new LinkedHashMap<>(body(1000, REASON, null));
        forgedTime.put("approvedAt", NOW.toString());
        forgedTime.put("readyAt", NOW.minusSeconds(60).toString());
        forgedTime.put("refundableUntil", NOW.plus(Duration.ofHours(72)).toString());
        forgedTime.put("requestedAt", NOW.toString());
        forgedTime.put("policyHours", 99999);
        rawRequest(expired.id(), newKey(), mapper.writeValueAsString(forgedTime), staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY015"));
        assertThat(refundCount(recent.id()) + refundCount(expired.id())).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "ACCEPTED", "MAKING", "READY"})
    void unfinishedOrdersExposeReadOnlySummaryButCannotBeRefunded(String state) throws Exception {
        PaidOrder order = paidOrder(state, NOW.minusSeconds(60));
        inspect(order.id(), staff).andExpect(status().isOk()).andExpect(jsonPath("$.data.canRefund").value(false));
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD006"));
        assertThat(refundCount(order.id())).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING_PAYMENT", "EXPIRED"})
    void unpaidOrdersAreNotExposedByRefundEndpoints(String state) throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, state);
        fixtures.ageOrderExpiresAt(orderId, Instant.now().plusSeconds(3600));
        inspect(orderId, staff).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("OD005"));
        request(orderId, newKey(), 1000, REASON, null, staff)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("OD005"));
    }

    @Test
    void eligibleOrderWithoutApprovedPaymentFailsExplicitly() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        inspect(orderId, staff).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PY005"));
        request(orderId, newKey(), 1000, REASON, null, staff)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PY005"));
    }

    @Test
    void ownerMayRefundTheirStoreWithoutAnExplicitStaffAssignment() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60), otherStoreId);
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        inspect(order.id(), staff).andExpect(status().isForbidden());
        request(order.id(), newKey(), 1000, REASON, null, owner).andExpect(status().isAccepted());
    }

    @Test
    void anotherMerchantOwnerCannotInspectOrRefundTheOrder() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        long foreignMerchant = fixtures.createMerchant(String.format("%010d", UUID.randomUUID().hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        long foreignOwner = fixtures.createStaffAccount(foreignMerchant, "OWNER", "foreign-" + UUID.randomUUID(),
                "testPassword123!", "다른 사장님", "ACTIVE");
        String authorization = staffToken(foreignOwner, foreignMerchant, AuthUser.Role.OWNER);
        inspect(order.id(), authorization).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        request(order.id(), newKey(), 1000, REASON, null, authorization).andExpect(status().isForbidden());
        assertThat(refundCount(order.id())).isZero();
    }

    @Test
    void inactiveAndChangedStaffClaimsCannotCreateOrReadRefunds() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        jdbc.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", staffId);
        assertForbidden(order.id(), staff);
        jdbc.update("UPDATE staff_account SET status='ACTIVE',role='OWNER' WHERE id=?", staffId);
        assertForbidden(order.id(), staff);
        jdbc.update("UPDATE staff_account SET role='STAFF' WHERE id=?", staffId);
        long foreignMerchant = fixtures.createMerchant(String.format("%010d", UUID.randomUUID().hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        assertForbidden(order.id(), staffToken(staffId, foreignMerchant, AuthUser.Role.STAFF));
        jdbc.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", ownerId);
        assertForbidden(order.id(), owner);
        assertThat(refundCount(order.id())).isZero();
    }

    @Test
    void customersAndAnonymousCallersCannotUseStaffRefundEndpoints() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        inspect(order.id(), customer).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("C003"));
        request(order.id(), newKey(), 1000, REASON, null, customer).andExpect(status().isForbidden());
        mvc.perform(get(refundPath(order.id()))).andExpect(status().isUnauthorized());
        mvc.perform(post(refundPath(order.id())).header("Idempotency-Key", newKey())
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body(1000, REASON, null))))
                .andExpect(status().isUnauthorized());
        assertThat(refundCount(order.id())).isZero();
    }

    @Test
    void missingAndInvalidOrderIdsHaveExplicitErrors() throws Exception {
        inspect(Long.MAX_VALUE, staff).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("OD005"));
        request(Long.MAX_VALUE, newKey(), 1000, REASON, null, staff)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("OD005"));
        mvc.perform(get("/api/v1/staff/orders/not-a-number/refund").header("Authorization", staff))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
    }

    @Test
    void concurrentIdenticalRequestsShareOnePersistedRefund() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = newKey();
        List<MvcResult> results = runConcurrently(List.of(
                () -> request(order.id(), key, 3000, REASON, MEMO, staff).andReturn(),
                () -> request(order.id(), key, 3000, REASON, MEMO, staff).andReturn()));
        List<Long> refundIds = new ArrayList<>();
        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus()).isEqualTo(202);
            refundIds.add(mapper.readTree(result.getResponse().getContentAsString()).at("/data/refundId").asLong());
        }
        assertThat(refundIds).hasSize(2).containsOnly(refundIds.getFirst());
        assertThat(refundCount(order.id())).isEqualTo(1);
        verifyNoInteractions(client);
    }

    @Test
    void concurrentDifferentKeysReserveOneRequestThenTheOtherCanUseTheRemainingBalance() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String firstKey = newKey();
        String secondKey = newKey();
        List<MvcResult> results = runConcurrently(List.of(
                () -> request(order.id(), firstKey, 4000, REASON, null, staff).andReturn(),
                () -> request(order.id(), secondKey, 6000, REASON, null, staff).andReturn()));
        assertThat(results.stream().map(result -> result.getResponse().getStatus()).toList()).containsExactlyInAnyOrder(202, 409);
        MvcResult rejected = results.stream().filter(result -> result.getResponse().getStatus() == 409).findFirst().orElseThrow();
        assertThat(mapper.readTree(rejected.getResponse().getContentAsString()).path("code").asText()).isEqualTo("PY016");
        assertThat(refundCount(order.id())).isEqualTo(1);
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
        processor.processBatch();
        boolean firstWon = results.getFirst().getResponse().getStatus() == 202;
        request(order.id(), firstWon ? secondKey : firstKey, firstWon ? 6000 : 4000, REASON, null, staff)
                .andExpect(status().isAccepted());
        processor.processBatch();
        assertSummary(order.id(), "REFUNDED", AMOUNT, 0, 0, false);
        assertThat(refundCount(order.id())).isEqualTo(2);
    }

    @Test
    void submissionFailureAfterInsertRollsBackAndAllowsTheSameKeyToRetry() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        String key = newKey();
        StaffRefundApi target = AopTestUtils.getUltimateTargetObject(refundApi);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new BusinessException(PaymentErrorCode.SETUP_NOT_READY);
        }).when(target).request(eq(order.id()), eq(staffId), eq(3000), eq(REASON), eq(MEMO), eq(key), any(), any());
        request(order.id(), key, 3000, REASON, MEMO, staff)
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PY006"));
        assertThat(refundCount(order.id())).isZero();
        assertSummary(order.id(), "COMPLETED", 0, 0, AMOUNT, true);
        doCallRealMethod().when(target).request(eq(order.id()), eq(staffId), eq(3000), eq(REASON), eq(MEMO), eq(key), any(), any());
        request(order.id(), key, 3000, REASON, MEMO, staff).andExpect(status().isAccepted());
        assertThat(refundCount(order.id())).isEqualTo(1);
    }

    @Test
    void workerDatabaseFailureRollsBackRefundAndOrderTogetherThenReconcilesWithTheSameKey() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        request(order.id(), newKey(), 3000, REASON, null, staff).andExpect(status().isAccepted());
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
        PaymentCancellationRepository target = AopTestUtils.getUltimateTargetObject(cancellationRepository);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("SYNTHETIC_REFUND_COMMIT_FAILURE");
        }).when(target).succeed(any(), any());
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo("COMPLETED");
        assertThat(paymentStatus(order.id())).isEqualTo("APPROVED");
        assertThat(latestRefundStatus(order.id())).isEqualTo("REQUESTED");
        assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='PARTIALLY_REFUNDED'", order.id()))
                .isZero();
        doCallRealMethod().when(target).succeed(any(), any());
        makeRefundDue(order.id());
        assertThat(processor.processBatch()).isEqualTo(1);
        assertSummary(order.id(), "PARTIALLY_REFUNDED", 3000, 0, 7000, true);
        assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='PARTIALLY_REFUNDED'", order.id()))
                .isEqualTo(1);
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(client, times(2)).cancelAmount(any(), keys.capture(), eq(3000), eq(AMOUNT));
        assertThat(keys.getAllValues()).containsExactly(keys.getValue(), keys.getValue());
    }

    @Test
    void concurrentWorkersUseOneLeaseAndCallTheProviderOutsideATransaction() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        request(order.id(), newKey(), 3000, REASON, null, staff).andExpect(status().isAccepted());
        CountDownLatch providerStarted = new CountDownLatch(1);
        CountDownLatch releaseProvider = new CountDownLatch(1);
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            providerStarted.countDown();
            if (!releaseProvider.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("PG 모의 호출 종료 대기 초과");
            }
            return true;
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(processor::processBatch);
            try {
                assertThat(providerStarted.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(processor.processBatch()).isZero();
            } finally {
                releaseProvider.countDown();
            }
            assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(1);
        }
        verify(client, times(1)).cancelAmount(any(), anyString(), eq(3000), eq(AMOUNT));
        assertSummary(order.id(), "PARTIALLY_REFUNDED", 3000, 0, 7000, true);
    }

    @Test
    void staleWorkerSuccessAfterLeaseReclaimDoesNotChangeCommittedOrderOrHistory() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        request(order.id(), newKey(), 3000, REASON, null, staff).andExpect(status().isAccepted());
        CountDownLatch originalProviderStarted = new CountDownLatch(1);
        CountDownLatch releaseOriginalProvider = new CountDownLatch(1);
        AtomicInteger providerCalls = new AtomicInteger();
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if (providerCalls.incrementAndGet() == 1) {
                originalProviderStarted.countDown();
                if (!releaseOriginalProvider.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("이전 PG 모의 호출 종료 대기 초과");
                }
            }
            return true;
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var originalWorker = executor.submit(processor::processBatch);
            try {
                assertThat(originalProviderStarted.await(5, TimeUnit.SECONDS)).isTrue();
                // 첫 worker의 영속 lease를 만료시켜 다음 worker가 새 attempt로 인수하도록 한다.
                makeRefundDue(order.id());
                assertThat(processor.processBatch()).isEqualTo(1);
                assertSummary(order.id(), "PARTIALLY_REFUNDED", 3000, 0, 7000, true);
                long committedVersion = jdbc.queryForObject("SELECT version FROM orders WHERE id=?", Long.class, order.id());
                Timestamp committedAt = jdbc.queryForObject("SELECT partially_refunded_at FROM orders WHERE id=?",
                        Timestamp.class, order.id());
                releaseOriginalProvider.countDown();
                assertThat(originalWorker.get(15, TimeUnit.SECONDS)).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT version FROM orders WHERE id=?", Long.class, order.id()))
                        .isEqualTo(committedVersion);
                assertThat(jdbc.queryForObject("SELECT partially_refunded_at FROM orders WHERE id=?", Timestamp.class, order.id()))
                        .isEqualTo(committedAt);
            } finally {
                releaseOriginalProvider.countDown();
            }
        }
        assertSummary(order.id(), "PARTIALLY_REFUNDED", 3000, 0, 7000, true);
        assertThat(refundCount(order.id())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='PARTIALLY_REFUNDED'", order.id()))
                .isEqualTo(1);
        ArgumentCaptor<PaymentCancellationRepository.Claim> claims = ArgumentCaptor.forClass(PaymentCancellationRepository.Claim.class);
        PaymentCancellationRepository repositoryTarget = AopTestUtils.getUltimateTargetObject(cancellationRepository);
        verify(repositoryTarget, times(2)).succeed(claims.capture(), any());
        assertThat(claims.getAllValues().stream().map(PaymentCancellationRepository.Claim::attempt).toList())
                .containsExactlyInAnyOrder(1, 2);
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(client, times(2)).cancelAmount(any(), keys.capture(), eq(3000), eq(AMOUNT));
        assertThat(keys.getAllValues()).containsExactly(keys.getValue(), keys.getValue());
    }

    @Test
    void pendingProviderResultKeepsTheReservationUntilAConfirmedSuccess() throws Exception {
        PaidOrder order = paidOrder("COMPLETED", NOW.minusSeconds(60));
        request(order.id(), newKey(), 3000, REASON, null, staff).andExpect(status().isAccepted());
        when(client.cancelAmount(any(), anyString(), anyInt(), anyInt())).thenReturn(false).thenReturn(true);
        assertThat(processor.processBatch()).isEqualTo(1);
        assertSummary(order.id(), "COMPLETED", 0, 3000, 7000, false);
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY016"));
        makeRefundDue(order.id());
        assertThat(processor.processBatch()).isEqualTo(1);
        assertSummary(order.id(), "PARTIALLY_REFUNDED", 3000, 0, 7000, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "SYSTEM"})
    void legacyCustomerAndAutomaticCancellationKeepTheirOriginalOrderStates(String actor, ApplicationEvents events) throws Exception {
        boolean customerCancellation = "CUSTOMER".equals(actor);
        Instant placedAt = NOW.minusSeconds(customerCancellation ? 60 : 600);
        PaidOrder order = paidOrder("REQUESTED", placedAt, null);
        if (customerCancellation) {
            mvc.perform(post("/api/v1/orders/{orderId}/cancel", order.id()).header("Authorization", customer)
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isAccepted());
        } else {
            assertThat(timeout.cancelIfOverdue(order.id(), NOW)).isTrue();
        }
        when(client.cancelFullPayment(any(), anyString(), anyString(), anyString())).thenReturn(true);
        assertThat(processor.processBatch()).isEqualTo(1);
        assertThat(orderStatus(order.id())).isEqualTo(customerCancellation ? "CANCELED" : "AUTO_CANCELED");
        assertThat(paymentStatus(order.id())).isEqualTo("CANCELED");
        verify(client, never()).cancelAmount(any(), anyString(), anyInt(), anyInt());
        request(order.id(), newKey(), 1000, REASON, null, staff)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD006"));
        assertThat(events.stream(OrderRefundedEvent.class)).isEmpty();
    }

    private record PaidOrder(long id, long paymentId, Instant approvedAt, Instant readyAt) { }

    private PaidOrder paidOrder(String state, Instant readyAt) {
        return paidOrder(state, readyAt, storeId);
    }

    private PaidOrder paidOrder(String state, Instant readyAt, long targetStore) {
        Instant approvedAt = readyAt == null ? NOW.minusSeconds(3600) : readyAt.minusSeconds(3600);
        return paidOrder(state, approvedAt, readyAt, targetStore);
    }

    private PaidOrder paidOrder(String state, Instant approvedAt, Instant readyAt) {
        return paidOrder(state, approvedAt, readyAt, storeId);
    }

    private PaidOrder paidOrder(String state, Instant approvedAt, Instant readyAt, long targetStore) {
        long orderId = fixtures.createOrder(memberId, targetStore, schoolId, state);
        fixtures.setOrderTimes(orderId, approvedAt, approvedAt);
        Instant persistedReadyAt = List.of("READY", "COMPLETED", "UNCLAIMED", "PARTIALLY_REFUNDED", "REFUNDED").contains(state)
                ? readyAt : null;
        jdbc.update("UPDATE orders SET subtotal_amount=?,total_amount=?,completed_at=?,ready_at=? WHERE id=?", AMOUNT, AMOUNT,
                "COMPLETED".equals(state) ? NOW.minusSeconds(30) : null, persistedReadyAt, orderId);
        long targetMenu = targetStore == storeId ? menuId : fixtures.createMenuItem(targetStore, "다른 매장 테스트 메뉴", AMOUNT, false);
        fixtures.createOrderLine(orderId, targetMenu, "테스트 메뉴", AMOUNT, 1);
        String reference = "staff-refund-" + UUID.randomUUID();
        jdbc.update("INSERT INTO payment (order_id,store_id,merchant_pg_id,pg_provider,attempt_no,pg_order_id,payment_key,"
                        + "amount,status,approved_at,confirm_idempotency_key,portone_store_id,portone_channel_key) "
                        + "VALUES (?,?,?,'INICIS_V2',1,?,?,?,'APPROVED',?,?,?,?)", orderId, targetStore, merchantPgId,
                reference, "test-transaction-" + UUID.randomUUID(), AMOUNT, approvedAt, newKey(), STORE, CHANNEL);
        long paymentId = jdbc.queryForObject("SELECT id FROM payment WHERE order_id=?", Long.class, orderId);
        return new PaidOrder(orderId, paymentId, approvedAt, persistedReadyAt);
    }

    private PaidOrder refundableOrder(String state) throws Exception {
        PaidOrder order = paidOrder("UNCLAIMED".equals(state) ? "READY" : state,
                NOW.minusSeconds("UNCLAIMED".equals(state) ? 1200 : 3600));
        if ("UNCLAIMED".equals(state)) {
            mvc.perform(post("/api/v1/staff/orders/{orderId}/cleanup", order.id()).header("Authorization", staff))
                    .andExpect(status().isOk());
            assertThat(orderStatus(order.id())).isEqualTo("UNCLAIMED");
        }
        return order;
    }

    private void restorePolicy() {
        jdbc.update("INSERT INTO payment_refund_policy (policy_key,refund_window_hours) VALUES ('STAFF_REFUND',72) "
                + "ON DUPLICATE KEY UPDATE refund_window_hours=72");
    }

    private void assertSummary(long orderId, String state, int refunded, int pending, int remaining, boolean canRefund) throws Exception {
        inspect(orderId, staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(state))
                .andExpect(jsonPath("$.data.totalAmount").value(AMOUNT))
                .andExpect(jsonPath("$.data.refundedAmount").value(refunded))
                .andExpect(jsonPath("$.data.pendingAmount").value(pending))
                .andExpect(jsonPath("$.data.remainingAmount").value(remaining))
                .andExpect(jsonPath("$.data.canRefund").value(canRefund));
    }

    private void assertTerminalViews(long orderId, String state, int refunded, int remaining) throws Exception {
        mvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(state))
                .andExpect(jsonPath("$.data.cancelable").value(false))
                .andExpect(jsonPath("$.data.refund.refundedAmount").value(refunded))
                .andExpect(jsonPath("$.data.refund.remainingAmount").value(remaining));
        mvc.perform(get("/api/v1/staff/orders/{orderId}", orderId).header("Authorization", staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(state))
                .andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"));
        mvc.perform(get("/api/v1/orders?filter=ACTIVE").header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").isEmpty());
        mvc.perform(get("/api/v1/orders?filter=HISTORY").header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].status").value(state));
        mvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.orders").isEmpty());
        mvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId).param("date", "2026-01-04")
                        .header("Authorization", staff)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[0].status").value(state));
        assertThat(queries.countActiveOrders(memberId)).isZero();
    }

    private void assertForbidden(long orderId, String authorization) throws Exception {
        inspect(orderId, authorization).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        request(orderId, newKey(), 1000, REASON, null, authorization)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    private Map<String, Object> body(int amount, String reason, String memo) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("amount", amount);
        value.put("reason", reason);
        if (memo != null) {
            value.put("customerMemo", memo);
        }
        return value;
    }

    private ResultActions request(long orderId, String key, int amount, String reason, String memo, String authorization) throws Exception {
        return rawRequest(orderId, key, mapper.writeValueAsString(body(amount, reason, memo)), authorization);
    }

    private ResultActions rawRequest(long orderId, String key, String body, String authorization) throws Exception {
        var request = post(refundPath(orderId)).header("Authorization", authorization)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mvc.perform(request);
    }

    private ResultActions inspect(long orderId, String authorization) throws Exception {
        return mvc.perform(get(refundPath(orderId)).header("Authorization", authorization));
    }

    private String refundPath(long orderId) {
        return "/api/v1/staff/orders/" + orderId + "/refund";
    }

    private JsonNode data(ResultActions response) throws Exception {
        return mapper.readTree(response.andReturn().getResponse().getContentAsString()).path("data");
    }

    private String staffToken(long id, long merchant, AuthUser.Role role) {
        return "Bearer " + tokens.encode(new AuthUser(id, AuthUser.SubjectType.STAFF, role, null, merchant), Instant.now());
    }

    private int refundCount(long orderId) {
        return count("SELECT COUNT(*) FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?", orderId);
    }

    private int count(String sql, long orderId) {
        return jdbc.queryForObject(sql, Integer.class, orderId);
    }

    private String orderStatus(long orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, orderId);
    }

    private String paymentStatus(long orderId) {
        return jdbc.queryForObject("SELECT status FROM payment WHERE order_id=?", String.class, orderId);
    }

    private String latestRefundStatus(long orderId) {
        return jdbc.queryForObject("SELECT c.status FROM payment_cancel c JOIN payment p ON p.id=c.payment_id "
                + "WHERE p.order_id=? ORDER BY c.id DESC LIMIT 1", String.class, orderId);
    }

    private void makeRefundDue(long orderId) {
        // worker와 같은 Java 시계로 이미 지난 시각을 넣어 DB/호스트의 미세한 시계 차이를 제거한다.
        jdbc.update("UPDATE payment_cancel c JOIN payment p ON p.id=c.payment_id SET c.next_retry_at=? "
                + "WHERE p.order_id=? AND c.status='REQUESTED'", Instant.now().minusSeconds(1), orderId);
    }

    private <T> List<T> runConcurrently(List<Callable<T>> operations) throws Exception {
        var ready = new CountDownLatch(operations.size());
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(operations.size())) {
            var futures = operations.stream().map(operation -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("환불 경합 시작 대기 초과");
                }
                return operation.call();
            })).toList();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<T> result = new ArrayList<>();
            for (var future : futures) {
                result.add(future.get(15, TimeUnit.SECONDS));
            }
            return result;
        }
    }

    private String newKey() {
        return UUID.randomUUID().toString();
    }

    private String kst(Instant instant) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(ZoneId.of("Asia/Seoul")).toOffsetDateTime());
    }
}
