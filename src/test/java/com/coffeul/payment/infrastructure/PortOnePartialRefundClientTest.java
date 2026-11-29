package com.coffeul.payment.infrastructure;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** 실제 PG를 호출하지 않고 직원 환불의 잔액 보호·요청별 완료 증거·재전송을 검증한다. */
class PortOnePartialRefundClientTest {

    private static final String GET = "https://api.portone.io/payments/partial-payment-test?storeId=store-test";
    private static final String POST = "https://api.portone.io/payments/partial-payment-test/cancel";
    private static final String KEY = "partial-persisted-key-12345";
    private static final PortOnePaymentClient.CancellationPayment PAYMENT =
            new PortOnePaymentClient.CancellationPayment("partial-payment-test", "tx-test", "store-test", "channel-test", 10000);

    private PortOnePaymentClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        var builder = PortOnePaymentClient.configure(RestClient.builder(), "dummy-partial-api-secret");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new PortOnePaymentClient(builder.build());
    }

    @Test
    void firstPartialRefundUsesAdminFixedReasonAndVerifiesMatchingCancellationId() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-own", "SUCCEEDED", 2000)));

        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isTrue();
        assertThat("매장 환불 요청".getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(80);
        server.verify();
    }

    @Test
    void laterPartialRefundKeepsOriginalTotalAndUsesSavedPreviousBalance() {
        String previous = cancellation("cancel-previous", "SUCCEEDED", 2000);
        lookup(payment("PARTIAL_CANCELLED", 2000, previous));
        post(KEY, 3000, 8000, "cancel-own", "SUCCEEDED", 3000);
        lookup(payment("PARTIAL_CANCELLED", 5000, previous, cancellation("cancel-own", "SUCCEEDED", 3000)));

        assertThat(client.cancelAmount(PAYMENT, KEY, 3000, 8000)).isTrue();
        server.verify();
    }

    @Test
    void refundingTheRemainingBalanceCanCompleteCancellation() {
        String previous = cancellation("cancel-previous", "SUCCEEDED", 6000);
        lookup(payment("PARTIAL_CANCELLED", 6000, previous));
        post(KEY, 4000, 4000, "cancel-own", "SUCCEEDED", 4000);
        lookup(payment("CANCELLED", 10000, previous, cancellation("cancel-own", "SUCCEEDED", 4000)));

        assertThat(client.cancelAmount(PAYMENT, KEY, 4000, 4000)).isTrue();
        server.verify();
    }

    @Test
    void staffMayRefundTheWholeOriginalAmountWithRequestSpecificProof() {
        lookup(payment("PAID", 0));
        post(KEY, 10000, 10000, "cancel-own", "SUCCEEDED", 10000);
        lookup(payment("CANCELLED", 10000, cancellation("cancel-own", "SUCCEEDED", 10000)));

        assertThat(client.cancelAmount(PAYMENT, KEY, 10000, 10000)).isTrue();
        server.verify();
    }

    @Test
    void repeatedKeyReplaysTheSameBodyAndConfirmsTheSameCancellationId() {
        String completed = payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-own", "SUCCEEDED", 2000));
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(completed);
        lookup(completed);
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(completed);

        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isTrue();
        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isTrue();
        server.verify();
    }

    @Test
    void timeoutRetryRecoversItsReceiptWithTheSameKeyAndSavedBalance() {
        lookup(payment("PAID", 0));
        server.expect(requestTo(POST)).andExpect(header("Idempotency-Key", "\"" + KEY + "\""))
                .andExpect(content().json(request(2000, 10000)))
                .andRespond(withException(new IOException("private upstream detail")));
        String completed = payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-own", "SUCCEEDED", 2000));
        lookup(completed);
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(completed);

        assertThatThrownBy(() -> client.cancelAmount(PAYMENT, KEY, 2000, 10000))
                .isInstanceOf(BusinessException.class).hasMessage(PaymentErrorCode.LOOKUP_UNAVAILABLE.message()).hasNoCause();
        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isTrue();
        server.verify();
    }

    @Test
    void failedVerificationGetRetriesWithTheSamePostReceiptAndBalance() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        server.expect(requestTo(GET)).andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("private verification detail"));
        String completed = payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-own", "SUCCEEDED", 2000));
        lookup(completed);
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(completed);

        assertThatThrownBy(() -> client.cancelAmount(PAYMENT, KEY, 2000, 10000))
                .isInstanceOf(BusinessException.class).hasMessage(PaymentErrorCode.LOOKUP_UNAVAILABLE.message()).hasNoCause();
        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isTrue();
        server.verify();
    }

    @Test
    void postWithoutACancellationIdCannotProveCompletion() {
        lookup(payment("PAID", 0));
        server.expect(requestTo(POST)).andRespond(withSuccess(
                "{\"cancellation\":{\"status\":\"SUCCEEDED\",\"totalAmount\":2000}}", MediaType.APPLICATION_JSON));
        fails(PaymentErrorCode.LOOKUP_UNAVAILABLE, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void requestedCancellationRemainsPendingUntilItsOwnSuccessIsVisible() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "REQUESTED", 2000);
        lookup(payment("PAID", 0, cancellation("cancel-own", "REQUESTED", 2000)));

        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isFalse();
        server.verify();
    }

    @Test
    void successfulPostAloneDoesNotProveCompletion() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(payment("PAID", 0));

        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isFalse();
        server.verify();
    }

    @Test
    void anotherCancellationWithTheSameAmountCannotConfirmThisRequest() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-other", "SUCCEEDED", 2000)));

        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isFalse();
        server.verify();
    }

    @Test
    void fullyCancelledAggregateWithoutCachedReceiptDoesNotBecomeSuccess() {
        lookup(payment("CANCELLED", 10000, cancellation("cancel-other", "SUCCEEDED", 10000)));
        server.expect(requestTo(POST)).andExpect(content().json(request(10000, 10000)))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"type\":\"PAYMENT_ALREADY_CANCELLED\",\"message\":\"private detail\"}"));

        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 10000, 10000));
    }

    @Test
    void expiredIdempotencyCacheCannotCauseASecondPartialRefund() {
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-own", "SUCCEEDED", 2000)));
        server.expect(requestTo(POST)).andExpect(header("Idempotency-Key", "\"" + KEY + "\""))
                .andExpect(content().json(request(2000, 10000)))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"type\":\"CANCELLABLE_AMOUNT_CONSISTENCY_BROKEN\"}"));

        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void externalPartialRefundWithUnexpectedBalanceStopsBeforePosting() {
        lookup(payment("PARTIAL_CANCELLED", 1500, cancellation("external", "SUCCEEDED", 1500)));
        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void externalCancellationAfterPostingDoesNotSilentlyChangeTheLocalSnapshot() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(payment("PARTIAL_CANCELLED", 2500, cancellation("cancel-own", "SUCCEEDED", 2000),
                cancellation("external", "SUCCEEDED", 500)));

        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void returnedReceiptMustHaveTheRequestedAmount() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 1000);
        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void matchingCancellationIdWithWrongAmountIsNotSuccess() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-own", "SUCCEEDED", 1000),
                cancellation("external", "SUCCEEDED", 1000)));
        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void duplicateCancellationIdsAreRejectedInsteadOfDoubleCounted() {
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("duplicate", "SUCCEEDED", 1000),
                cancellation("duplicate", "SUCCEEDED", 1000)));
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 8000));
    }

    @Test
    void aggregateAndSucceededHistoryMustAgreeBeforeAnyPost() {
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("old", "SUCCEEDED", 1000)));
        fails(PaymentErrorCode.LOOKUP_UNAVAILABLE, () -> client.cancelAmount(PAYMENT, KEY, 2000, 8000));
    }

    @Test
    void failedAndRequestedHistoryEntriesDoNotCountAsCompletedRefunds() {
        String failed = cancellation("old-failed", "FAILED", 1000);
        String pending = cancellation("old-pending", "REQUESTED", 500);
        lookup(payment("PAID", 0, failed, pending));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(payment("PARTIAL_CANCELLED", 2000, failed, pending, cancellation("cancel-own", "SUCCEEDED", 2000)));

        assertThat(client.cancelAmount(PAYMENT, KEY, 2000, 10000)).isTrue();
        server.verify();
    }

    @Test
    void failedPostReceiptNeedsManualReview() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "FAILED", 2000);
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void failedMatchingGetReceiptNeedsManualReview() {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "REQUESTED", 2000);
        lookup(payment("PAID", 0, cancellation("cancel-own", "FAILED", 2000)));
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"partial-payment-test", "tx-test", "store-test", "channel-test", "INICIS_V2", "V2", "KRW"})
    void originalContextMustMatchBeforeAnyMoneyOperation(String originalValue) {
        lookup(payment("PAID", 0).replace("\"" + originalValue + "\"", "\"different\""));
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"partial-payment-test", "tx-test", "store-test", "channel-test", "INICIS_V2", "V2", "KRW"})
    void verificationGetMustStillBelongToTheOriginalPayment(String originalValue) {
        lookup(payment("PAID", 0));
        post(KEY, 2000, 10000, "cancel-own", "SUCCEEDED", 2000);
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("cancel-own", "SUCCEEDED", 2000))
                .replace("\"" + originalValue + "\"", "\"different\""));
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void originalTotalMustStillMatchAfterPriorPartialRefunds() {
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("old", "SUCCEEDED", 2000))
                .replace("\"total\":10000", "\"total\":9999"));
        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 8000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"2000\"", "2000.5", "-1"})
    void malformedCancelledAmountNeverConfirmsOrPosts(String invalidAmount) {
        lookup(payment("PARTIAL_CANCELLED", 2000, cancellation("old", "SUCCEEDED", 2000))
                .replace("\"cancelled\":2000", "\"cancelled\":" + invalidAmount));
        fails(PaymentErrorCode.LOOKUP_UNAVAILABLE, () -> client.cancelAmount(PAYMENT, KEY, 2000, 8000));
    }

    @Test
    void missingCancellationHistoryOnPartialStateCannotProveTheBalance() {
        lookup(payment("PARTIAL_CANCELLED", 2000).replace(",\"cancellations\":[]", ""));
        fails(PaymentErrorCode.LOOKUP_UNAVAILABLE, () -> client.cancelAmount(PAYMENT, KEY, 2000, 8000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"READY", "FAILED", "UNKNOWN"})
    void unpaidOrUnsupportedPaymentStateStopsBeforePosting(String status) {
        lookup(payment(status, 0));
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @ParameterizedTest
    @CsvSource({"0,10000", "-1,10000", "2000,0", "2000,10001", "2001,2000", "2000,-1"})
    void invalidAmountOrSavedBalanceNeverReachesProvider(int amount, int balance) {
        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, amount, balance));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"short", "bad-key-with-space 12345", "bad-key-with-quote-\""})
    void invalidIdempotencyKeyNeverReachesProvider(String key) {
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, key, 2000, 10000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLABLE_AMOUNT_CONSISTENCY_BROKEN", "CANCEL_AMOUNT_EXCEEDS_CANCELLABLE_AMOUNT"})
    void upstreamBalanceErrorsBecomeFixedManualReviewErrors(String type) {
        lookup(payment("PAID", 0));
        server.expect(requestTo(POST)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"type\":\"" + type + "\",\"message\":\"private detail\"}"));
        fails(PaymentErrorCode.AMOUNT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @ParameterizedTest
    @CsvSource({"400,INVALID_REQUEST", "409,MAX_CANCEL_COUNT_REACHED"})
    void permanentlyInvalidRequestsNeedReviewInsteadOfRepeatingUnchanged(int status, String type) {
        lookup(payment("PAID", 0));
        server.expect(requestTo(POST)).andRespond(withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON).body("{\"type\":\"" + type + "\",\"message\":\"private detail\"}"));
        fails(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void unclassifiedPgProviderErrorsRemainRetryableWithoutInspectingTheirPrivateMessage() {
        lookup(payment("PAID", 0));
        server.expect(requestTo(POST)).andRespond(withStatus(HttpStatus.BAD_GATEWAY)
                .contentType(MediaType.APPLICATION_JSON).body("{\"type\":\"PG_PROVIDER\","
                        + "\"pgCode\":\"unclassified-test-code\",\"pgMessage\":\"private provider detail\"}"));
        fails(PaymentErrorCode.LOOKUP_UNAVAILABLE, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void providerFailureDoesNotExposeResponseBodyOrCause() {
        lookup(payment("PAID", 0));
        server.expect(requestTo(POST)).andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("private upstream response"));
        fails(PaymentErrorCode.LOOKUP_UNAVAILABLE, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void malformedProviderErrorBodyRemainsSanitized() {
        lookup(payment("PAID", 0));
        server.expect(requestTo(POST)).andRespond(withStatus(HttpStatus.BAD_REQUEST).body("not-json private detail"));
        fails(PaymentErrorCode.LOOKUP_UNAVAILABLE, () -> client.cancelAmount(PAYMENT, KEY, 2000, 10000));
    }

    @Test
    void requestIoIsForbiddenInsideAnActiveTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> client.cancelAmount(PAYMENT, KEY, 2000, 10000))
                    .isInstanceOf(IllegalStateException.class).hasMessage("CANCEL_IO_REQUIRES_NO_TRANSACTION");
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        server.verify();
    }

    private String payment(String status, int cancelled, String... entries) {
        return "{\"status\":\"" + status + "\",\"id\":\"partial-payment-test\",\"transactionId\":\"tx-test\","
                + "\"storeId\":\"store-test\",\"channel\":{\"key\":\"channel-test\",\"pgProvider\":\"INICIS_V2\"},"
                + "\"version\":\"V2\",\"currency\":\"KRW\",\"amount\":{\"total\":10000,\"cancelled\":" + cancelled
                + "},\"cancellations\":[" + String.join(",", entries) + "]}";
    }

    private String cancellation(String id, String status, int amount) {
        return "{\"id\":\"" + id + "\",\"status\":\"" + status + "\",\"totalAmount\":" + amount + "}";
    }

    private String request(int amount, int previousBalance) {
        return "{\"storeId\":\"store-test\",\"reason\":\"매장 환불 요청\",\"requester\":\"ADMIN\","
                + "\"amount\":" + amount + ",\"currentCancellableAmount\":" + previousBalance + "}";
    }

    private void lookup(String response) {
        server.expect(requestTo(GET)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }

    private void post(String key, int amount, int previousBalance, String id, String status, int responseAmount) {
        server.expect(requestTo(POST)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "PortOne dummy-partial-api-secret"))
                .andExpect(header("Idempotency-Key", "\"" + key + "\""))
                .andExpect(content().json(request(amount, previousBalance)))
                .andRespond(withSuccess("{\"cancellation\":" + cancellation(id, status, responseAmount) + "}",
                        MediaType.APPLICATION_JSON));
    }

    private void fails(PaymentErrorCode code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.errorCode()).isEqualTo(code);
            assertThat(error).hasMessage(code.message()).hasNoCause();
        });
        server.verify();
    }
}
