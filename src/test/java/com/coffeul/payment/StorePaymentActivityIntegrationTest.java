package com.coffeul.payment;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.payment.infrastructure.StorePaymentActivityRepository;
import com.coffeul.payment.infrastructure.StorePaymentActivityRepository.DailyActivity;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class StorePaymentActivityIntegrationTest extends AbstractIntegrationTest {
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final LocalDate DAY = LocalDate.of(2026, 11, 25);
    private static final LocalDateTime KST_DAY_START_UTC = DAY.atStartOfDay().minusHours(9);

    @Autowired private StorePaymentActivityRepository activity;
    @Autowired private JdbcTemplate jdbc;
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
