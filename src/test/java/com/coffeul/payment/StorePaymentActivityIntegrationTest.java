package com.coffeul.payment;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.common.error.BusinessException;
import com.coffeul.order.application.OrderStaffSalesService;
import com.coffeul.order.application.OrderStaffSalesService.Period;
import com.coffeul.payment.api.StoreSalesReadApi.MenuSales;
import com.coffeul.payment.api.StoreSalesReadApi;
import com.coffeul.store.api.StorePinErrorCode;
import com.coffeul.store.api.StorePinVerificationPort;
import com.coffeul.store.application.StorePinService;
import com.coffeul.payment.infrastructure.StorePaymentActivityRepository;
import com.coffeul.payment.infrastructure.StorePaymentActivityRepository.DailyActivity;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StorePaymentActivityIntegrationTest extends AbstractIntegrationTest {
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final String PIN_PROOF = "synthetic-sales-proof";
    private static final LocalDate DAY = LocalDate.of(2026, 11, 25);
    private static final LocalDateTime KST_DAY_START_UTC = DAY.atStartOfDay().minusHours(9);

    @Autowired private StorePaymentActivityRepository activity;
    @Autowired private OrderStaffSalesService sales;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JwtAccessTokenService tokens;
    @MockitoBean private StorePinService pin;
    @MockitoSpyBean private StoreSalesReadApi salesReads;
    private TestFixtures fixtures;
    private long memberId;
    private long schoolId;
    private long merchantId;
    private long storeId;
    private long fakePgId;

    @BeforeEach
    void createStore() {
        fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("승인 환불 집계-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "집계 테스트 매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "activity-" + unique + "@test.ac.kr", "ACTIVE");
        fakePgId = createPg("FAKE");
    }

    @Test
    void filtersByHalfOpenBoundariesInTheSuppliedOffset() {
        LocalDateTime before = KST_DAY_START_UTC.minusNanos(1_000);
        LocalDateTime end = KST_DAY_START_UTC.plusDays(1);
        long beforePayment = payment(order(storeId, "COMPLETED"), storeId, fakePgId, "FAKE",
                "APPROVED", 4000, before);
        payment(order(storeId, "COMPLETED"), storeId, fakePgId, "FAKE", "APPROVED", 5000, KST_DAY_START_UTC);
        payment(order(storeId, "COMPLETED"), storeId, fakePgId, "FAKE", "APPROVED", 6000, end.minusNanos(1_000));
        payment(order(storeId, "COMPLETED"), storeId, fakePgId, "FAKE", "APPROVED", 7000, end);
        refund(beforePayment, 100, "SUCCEEDED", before);
        refund(beforePayment, 200, "SUCCEEDED", KST_DAY_START_UTC);
        refund(beforePayment, 300, "SUCCEEDED", end.minusNanos(1_000));
        refund(beforePayment, 400, "SUCCEEDED", end);

        assertThat(activity.findByDay(storeId, DAY, DAY.plusDays(1), KST))
                .containsExactly(new DailyActivity(DAY, "FAKE", true, 2, 11_000, 2, 500));
        assertThat(activity.findByDay(storeId, DAY, DAY.plusDays(1), ZoneOffset.UTC))
                .containsExactly(new DailyActivity(DAY, "FAKE", true, 2, 13_000, 2, 700));
    }

    @Test
    void countsEachApprovalOnceAndEachSuccessfulPartialOnItsOwnDate() {
        long placed = payment(order(storeId, "CANCELED"), storeId, fakePgId, "FAKE",
                "CANCELED", 10_000, KST_DAY_START_UTC);
        long compensated = payment(order(storeId, "EXPIRED"), storeId, fakePgId, "FAKE",
                "CANCELED", 6000, KST_DAY_START_UTC.plusHours(1));
        LocalDateTime following = KST_DAY_START_UTC.plusDays(1);
        refund(placed, 1000, "SUCCEEDED", KST_DAY_START_UTC.plusHours(2));
        refund(placed, 2000, "SUCCEEDED", following);
        refund(placed, 7000, "SUCCEEDED", following.plusHours(1));
        refund(placed, 400, "REQUESTED", null);
        refund(placed, 500, "FAILED", following);
        refund(placed, 100, "SUCCEEDED", null);
        refund(compensated, 6000, "SUCCEEDED", following);
        payment(order(storeId, "PENDING_PAYMENT"), storeId, fakePgId, "FAKE", "UNKNOWN", 8000, null);
        payment(order(storeId, "PENDING_PAYMENT"), storeId, fakePgId, "FAKE", "FAILED", 9000, following);

        assertThat(activity.findByDay(storeId, DAY, DAY.plusDays(2), KST)).containsExactly(
                new DailyActivity(DAY, "FAKE", false, 1, 6000, 0, 0),
                new DailyActivity(DAY, "FAKE", true, 1, 10_000, 1, 1000),
                new DailyActivity(DAY.plusDays(1), "FAKE", false, 0, 0, 1, 6000),
                new DailyActivity(DAY.plusDays(1), "FAKE", true, 0, 0, 2, 9000));
    }

    @Test
    void isolatesStoreAndKeepsProviderAndLargeTotalsIntact() {
        long otherStoreId = fixtures.createStore(merchantId, schoolId, "다른 매장", "OPEN");
        long otherPgId = createPg("TEST_SECOND_PG");
        int amount = Integer.MAX_VALUE;
        long first = payment(order(storeId, "CANCELED"), storeId, fakePgId, "FAKE",
                "CANCELED", amount, KST_DAY_START_UTC);
        long second = payment(order(storeId, "CANCELED"), storeId, fakePgId, "FAKE",
                "CANCELED", amount, KST_DAY_START_UTC);
        refund(first, amount, "SUCCEEDED", KST_DAY_START_UTC);
        refund(second, amount, "SUCCEEDED", KST_DAY_START_UTC);
        payment(order(storeId, "COMPLETED"), storeId, otherPgId, "TEST_SECOND_PG",
                "APPROVED", 2500, KST_DAY_START_UTC);
        long foreign = payment(order(otherStoreId, "COMPLETED"), otherStoreId, fakePgId, "FAKE",
                "APPROVED", 3000, KST_DAY_START_UTC);
        long mismatched = payment(order(otherStoreId, "COMPLETED"), storeId, fakePgId, "FAKE",
                "APPROVED", 3500, KST_DAY_START_UTC);
        refund(foreign, 100, "SUCCEEDED", KST_DAY_START_UTC);
        refund(mismatched, 100, "SUCCEEDED", KST_DAY_START_UTC);

        assertThat(activity.findByDay(storeId, DAY, DAY.plusDays(1), KST)).containsExactly(
                new DailyActivity(DAY, "FAKE", true, 2, 2L * amount, 2, 2L * amount),
                new DailyActivity(DAY, "TEST_SECOND_PG", true, 1, 2500, 0, 0));
        assertThat(activity.findByDay(otherStoreId, DAY, DAY.plusDays(1), KST))
                .containsExactly(new DailyActivity(DAY, "FAKE", true, 1, 3000, 1, 100));
    }

    @Test
    void returnsEmptyOnlyForAValidRangeWithoutActivity() {
        assertThat(activity.findByDay(storeId, DAY, DAY.plusDays(1), KST)).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> activity.findByDay(storeId, DAY, DAY, KST));
        assertThatIllegalArgumentException().isThrownBy(() -> activity.findByDay(storeId, DAY.plusDays(1), DAY, KST));
    }

    @Test
    void creditsCrossMidnightApprovalAndLaterPartialRefundsToTheOriginalApprovalDay() {
        setStoreCreatedAt();
        var approvedDay = LocalDate.of(2026, 1, 9);
        var midnight = approvedDay.atStartOfDay().minusHours(9);
        long paid = order(storeId, "COMPLETED");
        jdbc.update("UPDATE orders SET status='UNCLAIMED', unclaimed_at=? WHERE id=?", midnight.plusHours(1), paid);
        long paymentId = payment(paid, storeId, fakePgId, "FAKE", "APPROVED", 10_000, midnight);
        jdbc.update("UPDATE payment SET created_at=? WHERE id=?", midnight.minusMinutes(1), paymentId);
        refund(paymentId, 1000, "SUCCEEDED", midnight.plusDays(1));
        refund(paymentId, 2000, "SUCCEEDED", midnight.plusDays(2));
        refund(paymentId, 1500, "FAILED", midnight.plusDays(2));
        long unplaced = payment(order(storeId, "EXPIRED"), storeId, fakePgId, "FAKE", "CANCELED", 6000, midnight);
        refund(unplaced, 6000, "SUCCEEDED", midnight.plusDays(1));

        var report = sales.read(owner(), storeId, Period.DAY, approvedDay, PIN_PROOF);
        assertThat(report.totals()).isEqualTo(new OrderStaffSalesService.Totals(10_000, 3000, 7000, 1, 1, 2));
        assertThat(report.days()).hasSize(1);
        assertThat(report.days().getFirst().hours()).singleElement()
                .satisfies(hour -> assertThat(hour.hour()).isZero());
        assertThat(sales.read(owner(), storeId, Period.DAY, approvedDay.minusDays(1), PIN_PROOF).totals().netAmount()).isZero();
        assertThat(sales.read(owner(), storeId, Period.DAY, approvedDay.plusDays(1), PIN_PROOF).totals().refundedAmount()).isZero();
    }

    @Test
    void returnsMondayThroughSundayAndCalendarMonthFromTheStoresEarliestAvailableMonday() {
        setStoreCreatedAt();
        var anchor = LocalDate.of(2026, 1, 8);
        var monday = LocalDate.of(2026, 1, 5);
        var sunday = monday.plusDays(6);
        var weekly = sales.read(owner(), storeId, Period.WEEK, anchor, PIN_PROOF);
        assertThat(weekly.firstAvailableDate()).isEqualTo(monday);
        assertThat(weekly.fromInclusive()).isEqualTo(monday);
        assertThat(weekly.toExclusive()).isEqualTo(sunday.plusDays(1));
        assertThat(weekly.days()).extracting(OrderStaffSalesService.Day::date)
                .containsExactlyElementsOf(monday.datesUntil(sunday.plusDays(1)).toList());
        assertThat(weekly.days()).allSatisfy(day -> assertThat(day.totals().netAmount()).isZero());
        var monthly = sales.read(owner(), storeId, Period.MONTH, anchor, PIN_PROOF);
        assertThat(monthly.fromInclusive()).isEqualTo(monday);
        assertThat(monthly.toExclusive()).isEqualTo(LocalDate.of(2026, 2, 1));
        assertThat(monthly.days()).hasSize(27);
        assertThatThrownBy(() -> sales.read(owner(), storeId, Period.DAY, monday.minusDays(1), PIN_PROOF))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> sales.read(owner(), storeId, Period.MONTH, anchor.minusMonths(1), PIN_PROOF))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void ranksGrossQuantityBeforeRefundsAndUsesTheLatestHistoricalNameForEachMenu() {
        setStoreCreatedAt();
        LocalDate january = LocalDate.of(2026, 1, 9);
        LocalDateTime midnight = january.atStartOfDay().minusHours(9);
        long first = order(storeId, "COMPLETED");
        long second = order(storeId, "COMPLETED");
        long firstPayment = payment(first, storeId, fakePgId, "FAKE", "CANCELED", 2500, midnight);
        payment(second, storeId, fakePgId, "FAKE", "APPROVED", 4000, midnight.plusHours(1));
        refund(firstPayment, 2500, "SUCCEEDED", midnight.plusDays(1));
        long renamedMenu = fixtures.createMenuItem(storeId, "현재 메뉴명", 1000, false);
        long otherMenu = fixtures.createMenuItem(storeId, "다른 메뉴", 500, false);
        fixtures.createOrderLine(first, renamedMenu, "이전 이름", 1000, 2);
        fixtures.createOrderLine(second, renamedMenu, "당시 새 이름", 1000, 2);
        fixtures.createOrderLine(second, otherMenu, "다른 이름", 500, 3);

        assertThat(sales.read(owner(), storeId, Period.DAY, january, PIN_PROOF).topMenus()).containsExactly(
                new MenuSales(renamedMenu, "당시 새 이름", 4, 4000),
                new MenuSales(otherMenu, "다른 이름", 3, 1500));
    }

    @Test
    void validatesLiveRoleAndAssignedStoreBeforeReadingSales() {
        setStoreCreatedAt();
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "sales-" + UUID.randomUUID(),
                "test-password", "테스트 직원", "ACTIVE");
        AuthUser staff = new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId);
        var date = LocalDate.of(2026, 1, 8);
        assertThatThrownBy(() -> sales.read(staff, storeId, Period.DAY, date, PIN_PROOF))
                .isInstanceOf(BusinessException.class);
        fixtures.createStaffStore(staffId, storeId);
        assertThat(sales.read(staff, storeId, Period.DAY, date, PIN_PROOF).days()).hasSize(1);
        jdbc.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", staffId);
        assertThatThrownBy(() -> sales.read(staff, storeId, Period.DAY, date, PIN_PROOF))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void salesEndpointValidatesTheActorStoreScopeAndProofBeforeReading() throws Exception {
        setStoreCreatedAt();
        AuthUser owner = owner();
        String bearer = "Bearer " + tokens.encode(owner, Instant.now());
        String route = "/api/v1/staff/stores/{storeId}/sales";
        mvc.perform(get(route, storeId).param("period", "DAY").param("date", "2026-01-09"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(route, storeId).header("Authorization", bearer)
                        .param("period", "DAY").param("date", "2026-01-09"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN001"));

        doThrow(new BusinessException(StorePinErrorCode.INVALID_PROOF))
                .when(pin).requireProof(owner, storeId, StorePinVerificationPort.Scope.SALES, "expired-proof");
        mvc.perform(get(route, storeId).header("Authorization", bearer).header("X-Store-Pin-Proof", "expired-proof")
                        .param("period", "DAY").param("date", "2026-01-09"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN001"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verify(salesReads, never()).readByApprovalDate(anyLong(), any(), any(), any());
        mvc.perform(get(route, storeId).header("Authorization", bearer).header("X-Store-Pin-Proof", PIN_PROOF)
                        .param("period", "WEEK").param("date", "2026-01-09"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.firstAvailableDate").value("2026-01-05"))
                .andExpect(jsonPath("$.data.days.length()").value(7));
        verify(pin).requireProof(owner, storeId, StorePinVerificationPort.Scope.SALES, PIN_PROOF);

        mvc.perform(get(route, storeId).header("Authorization", bearer).header("X-Store-Pin-Proof", PIN_PROOF)
                        .param("date", "2026-01-09"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
    }

    private void setStoreCreatedAt() {
        jdbc.update("UPDATE store SET created_at=? WHERE id=?", LocalDateTime.of(2026, 1, 7, 18, 0), storeId);
    }

    private AuthUser owner() {
        long id = fixtures.createStaffAccount(merchantId, "OWNER", "sales-" + UUID.randomUUID(),
                "test-password", "테스트 사장님", "ACTIVE");
        return new AuthUser(id, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId);
    }

    private long createPg(String provider) {
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref) VALUES (?,?,?,?)",
                merchantId, provider, "synthetic-test-client", "fake://isolated-test");
        return jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id=? AND pg_provider=?",
                Long.class, merchantId, provider);
    }

    private long order(long store, String status) {
        return fixtures.createOrder(memberId, store, schoolId, status);
    }

    private long payment(long orderId, long store, long pgId, String provider, String status, int amount,
                         LocalDateTime approvedAt) {
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO payment (order_id,store_id,merchant_pg_id,pg_provider,attempt_no,pg_order_id,
                    payment_key,amount,status,approved_at,confirm_idempotency_key)
                VALUES (?,?,?,?,1,?,?,?,?,?,?)
                """, orderId, store, pgId, provider, "test-" + key, approvedAt == null ? null : "approved-" + key,
                amount, status, approvedAt, "confirmation-" + key);
        return jdbc.queryForObject("SELECT id FROM payment WHERE pg_order_id=?", Long.class, "test-" + key);
    }

    private void refund(long paymentId, int amount, String status, LocalDateTime succeededAt) {
        jdbc.update("""
                INSERT INTO payment_cancel (payment_id,cancel_amount,cancel_reason,requested_by_type,status,
                    idempotency_key,succeeded_at) VALUES (?,?,'합성 테스트','SYSTEM',?,?,?)
                """, paymentId, amount, status, UUID.randomUUID().toString(), succeededAt);
    }
}
