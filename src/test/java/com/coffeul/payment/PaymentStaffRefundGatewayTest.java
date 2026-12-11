package com.coffeul.payment;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.application.PaymentCancellationGateway;
import com.coffeul.payment.infrastructure.PaymentCancellationRepository.Claim;
import com.coffeul.payment.infrastructure.PaymentCancellationRepository.Payment;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 신규 직원 환불과 기존 전액 주문 취소의 PG 호출 계약을 분리해서 검증한다. */
class PaymentStaffRefundGatewayTest {

    private static final String KEY = "staff-refund-persisted-key-12345";
    private static final Payment PAYMENT = new Payment(1L, 2L, "INICIS_V2", "payment-test", "tx-test",
            "store-test", "channel-test", 10000, "APPROVED", false, "CARD");
    private static final PortOnePaymentClient.CancellationPayment ORIGINAL =
            new PortOnePaymentClient.CancellationPayment("payment-test", "tx-test", "store-test", "channel-test", 10000);

    private PortOnePaymentClient client;
    private PaymentCancellationGateway gateway;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        client = mock(PortOnePaymentClient.class);
        ObjectProvider<PortOnePaymentClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(client);
        when(provider.getObject()).thenReturn(client);
        gateway = new PaymentCancellationGateway(
                new MockEnvironment().withProperty("coffeul.payment.gateway", "portone"), provider);
    }

    @Test
    void staffRefundPassesOriginalAmountAndSavedRemainingWithoutForwardingTheLongLocalReason() {
        String localReason = "가".repeat(200);
        Claim claim = new Claim(3L, PAYMENT, 2000, KEY, 1, "STAFF", localReason, "STAFF_REFUND", 8000);
        when(client.cancelAmount(ORIGINAL, KEY, 2000, 8000)).thenReturn(true);

        assertThat(gateway.cancel(claim)).isTrue();
        assertThat(claim.reason()).isEqualTo(localReason);
        verify(client).cancelAmount(ORIGINAL, KEY, 2000, 8000);
        verify(client, never()).cancelFullPayment(any(), anyString(), anyString(), anyString());
    }

    @Test
    void retryKeepsThePersistedAmountBalanceAndIdempotencyKey() {
        when(client.cancelAmount(ORIGINAL, KEY, 2000, 8000)).thenReturn(false, true);
        Claim first = new Claim(3L, PAYMENT, 2000, KEY, 1, "STAFF", "고객 요청", "STAFF_REFUND", 8000);
        Claim retry = new Claim(3L, PAYMENT, 2000, KEY, 2, "STAFF", "고객 요청", "STAFF_REFUND", 8000);

        assertThat(gateway.cancel(first)).isFalse();
        assertThat(gateway.cancel(retry)).isTrue();
        verify(client, times(2)).cancelAmount(ORIGINAL, KEY, 2000, 8000);
    }

    @ParameterizedTest
    @MethodSource("invalidStaffRefundAmounts")
    void invalidStaffRefundSnapshotsNeverReachTheClient(int amount, Integer remaining) {
        Claim claim = new Claim(3L, PAYMENT, amount, KEY, 1, "STAFF", "고객 요청", "STAFF_REFUND", remaining);
        assertThatThrownBy(() -> gateway.cancel(claim)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(PaymentErrorCode.AMOUNT_MISMATCH));
        verifyNoInteractions(client);
    }

    static Stream<Arguments> invalidStaffRefundAmounts() {
        return Stream.of(Arguments.of(2000, null), Arguments.of(0, 10000), Arguments.of(-1, 10000),
                Arguments.of(2000, 0), Arguments.of(2001, 2000), Arguments.of(2000, 10001));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "SYSTEM"})
    void staffRefundRequiresTheStaffActor(String actor) {
        Claim claim = new Claim(3L, PAYMENT, 2000, KEY, 1, actor, "고객 요청", "STAFF_REFUND", 10000);
        assertThatThrownBy(() -> gateway.cancel(claim)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH));
        verifyNoInteractions(client);
    }

    @Test
    void legacyOrderCancellationStillRequiresTheWholeOriginalAmount() {
        Claim claim = new Claim(3L, PAYMENT, 2000, KEY, 1, "STAFF", "매장 거절");
        assertThatThrownBy(() -> gateway.cancel(claim)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(PaymentErrorCode.AMOUNT_MISMATCH));
        verifyNoInteractions(client);
    }

    @Test
    void legacyFullCancellationKeepsItsOriginalRequesterAndReason() {
        Claim claim = new Claim(3L, PAYMENT, 10000, KEY, 1, "STAFF", "매장 거절");
        when(client.cancelFullPayment(ORIGINAL, KEY, "ADMIN", "매장 거절")).thenReturn(true);

        assertThat(gateway.cancel(claim)).isTrue();
        verify(client).cancelFullPayment(ORIGINAL, KEY, "ADMIN", "매장 거절");
        verify(client, never()).cancelAmount(any(), anyString(), anyInt(), anyInt());
    }

    /** app_review=true였던 과거 실출금 심사 주문(카드 승인)은 로컬 보상이 아니라 기존 PG 취소를 반드시 호출해야 한다. */
    @Test
    void legacyRealChargedAppReviewPaymentStillCallsThePgInsteadOfSkippingCancellation() {
        Payment realChargedAppReviewPayment = new Payment(1L, 2L, "INICIS_V2", "payment-test", "tx-test",
                "store-test", "channel-test", 10000, "APPROVED", true, "CARD");
        Claim claim = new Claim(3L, realChargedAppReviewPayment, 10000, KEY, 1, "STAFF", "매장 거절");
        when(client.cancelFullPayment(ORIGINAL, KEY, "ADMIN", "매장 거절")).thenReturn(true);

        assertThat(gateway.cancel(claim)).isTrue();
        verify(client).cancelFullPayment(ORIGINAL, KEY, "ADMIN", "매장 거절");
    }

    @Test
    void locallyApprovedAppReviewPaymentSkipsThePgWithoutCallingTheClient() {
        Payment locallyApprovedPayment = new Payment(1L, 2L, "INICIS_V2", "payment-test", "APP_REVIEW-payment-test",
                "store-test", "channel-test", 10000, "APPROVED", true, "APP_REVIEW");
        Claim claim = new Claim(3L, locallyApprovedPayment, 10000, KEY, 1, "STAFF", "매장 거절");

        assertThat(gateway.cancel(claim)).isTrue();
        verifyNoInteractions(client);
    }

    /** 로컬 취소는 심사 표시(app_review)와 로컬 승인 수단이 둘 다 있어야 한다. */
    @Test
    void nonReviewPaymentIsNeverCancelledLocallyEvenIfItsMethodLooksLocal() {
        Payment ordinary = new Payment(1L, 2L, "INICIS_V2", "payment-test", "tx-test",
                "store-test", "channel-test", 10000, "APPROVED", false, "APP_REVIEW");
        Claim claim = new Claim(3L, ordinary, 10000, KEY, 1, "STAFF", "매장 거절");
        when(client.cancelFullPayment(ORIGINAL, KEY, "ADMIN", "매장 거절")).thenReturn(true);

        assertThat(gateway.cancel(claim)).isTrue();
        verify(client).cancelFullPayment(ORIGINAL, KEY, "ADMIN", "매장 거절");
    }
}
