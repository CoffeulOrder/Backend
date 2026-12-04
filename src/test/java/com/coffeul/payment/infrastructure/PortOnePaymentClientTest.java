package com.coffeul.payment.infrastructure;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.api.PortOnePaymentApi.ReceiptMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class PortOnePaymentClientTest {
    private static final String URL = "https://api.portone.io/payments/payment-test?storeId=store-test";
    private static final String PAID = """
            {"status":"PAID", "id":"payment-test", "transactionId":"tx-test", "version":"V2",
             "storeId":"store-test", "currency":"KRW", "amount":{"total":4500},
             "channel":{"key":"channel-test","pgProvider":"INICIS_V2"}, "method":{"type":"CARD"},
             "paidAt":"2026-11-12T12:00:00+09:00"}
            """;

    private MockRestServiceServer server;
    private PortOnePaymentClient client;

    @BeforeEach
    void setUp() {
        var builder = PortOnePaymentClient.configure(RestClient.builder(), "unit-test-placeholder");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new PortOnePaymentClient(builder.build());
    }

    @Test
    void authenticatesServerLookupAndParsesApprovedPayment() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "PortOne unit-test-placeholder"))
                .andRespond(withSuccess(PAID, MediaType.APPLICATION_JSON));
        assertThat(client.getPaidPayment("payment-test", "store-test")).isEqualTo(
                new PortOnePaymentClient.PaidPayment("payment-test", "tx-test", "store-test", "channel-test",
                        "INICIS_V2", "V2", "KRW", 4500, "CARD", Instant.parse("2026-11-12T03:00:00Z")));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111-11**-****-1111", "4111111111111111", "****1111"})
    void approvedCardCapturesOnlyTrailingFourDigits(String cardNumber) {
        var payment = paidWithMethod("""
                {"type":"PaymentMethodCard", "card":{"number":"%s"},
                 "approvalNumber":"04135789", "installment":{"month":0}}
                """.formatted(cardNumber));

        assertThat(payment.method()).isEqualTo("PaymentMethodCard");
        assertThat(payment.receiptMetadata()).isEqualTo(new ReceiptMetadata("1111", 0, "04135789", null));
    }

    @Test
    void approvedEasyPayReadsNestedCardWithoutReplacingMethodType() {
        var payment = paidWithMethod("""
                {"type":"PaymentMethodEasyPay", "provider":"KAKAOPAY",
                 "easyPayMethod":{"type":"PaymentMethodCard", "card":{"number":"************1234"},
                                   "approvalNumber":"05781346", "installment":{"month":3}}}
                """);

        assertThat(payment.method()).isEqualTo("PaymentMethodEasyPay");
        assertThat(payment.receiptMetadata()).isEqualTo(new ReceiptMetadata("1234", 3, "05781346", "KAKAOPAY"));
    }

    @Test
    void nonCardEasyPayKeepsOnlyItsProvider() {
        var payment = paidWithMethod("""
                {"type":"PaymentMethodEasyPay", "provider":"NAVERPAY",
                 "easyPayMethod":{"type":"PaymentMethodTransfer", "bank":"TEST"}}
                """);

        assertThat(payment.receiptMetadata()).isEqualTo(new ReceiptMetadata(null, null, null, "NAVERPAY"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"3\"", "3.0", "-1", "70000", "null"})
    void ambiguousOrMalformedOptionalReceiptDataDoesNotBlockApproval(String months) {
        var payment = paidWithMethod("""
                {"type":"PaymentMethodCard", "card":{"number":"4111-1111-1111-****", "bin":"411111"},
                 "approvalNumber":"4111-1111-1111-1111", "installment":{"month":%s}}
                """.formatted(months));

        assertThat(payment.transactionId()).isEqualTo("tx-test");
        assertThat(payment.receiptMetadata()).isEqualTo(ReceiptMetadata.NONE);
    }

    @Test
    void pendingStatusCannotBeTreatedAsPaid() {
        server.expect(requestTo(URL)).andRespond(withSuccess("{\"status\":\"READY\"}", MediaType.APPLICATION_JSON));
        assertLookupFails(PaymentErrorCode.NOT_PAID);
    }

    @Test
    void providerNotFoundIsAnUnconfirmedPayment() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertLookupFails(PaymentErrorCode.NOT_PAID);
    }

    @Test
    void providerFailureReturnsRetryableError() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertLookupFails(PaymentErrorCode.LOOKUP_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"READY", "FAILED", "PAID", "PENDING", "CANCELLED", "NEW_FUTURE_STATE"})
    void checkoutStateLookupPreservesStatusAndPaymentContext(String status) {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "PortOne unit-test-placeholder"))
                .andRespond(withSuccess(PAID.replace("\"PAID\"", "\"" + status + "\""), MediaType.APPLICATION_JSON));
        assertThat(client.getCheckoutState("payment-test", "store-test")).contains(
                new PortOnePaymentClient.CheckoutState(status, "payment-test", "store-test", "channel-test",
                        "INICIS_V2", "V2", "KRW", 4500));
        server.verify();
    }

    @Test
    void checkoutNotFoundIsDistinctFromProviderFailure() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(client.getCheckoutState("payment-test", "store-test")).isEmpty();
        assertThatExceptionOfType(BusinessException.class).isThrownBy(() -> client.getCheckoutState("payment-test", "store-test"))
                .satisfies(error -> assertThat(error.errorCode()).isEqualTo(PaymentErrorCode.LOOKUP_UNAVAILABLE));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4500.5", "\"4500\"", "null", "-1"})
    void malformedRetryAmountCannotOpenCheckout(String amount) {
        server.expect(requestTo(URL)).andRespond(withSuccess(PAID.replace("4500", amount), MediaType.APPLICATION_JSON));
        assertThatExceptionOfType(BusinessException.class).isThrownBy(() -> client.getCheckoutState("payment-test", "store-test"))
                .satisfies(error -> assertThat(error.errorCode()).isEqualTo(PaymentErrorCode.LOOKUP_UNAVAILABLE));
        server.verify();
    }

    @Test
    void retryLookupRejectsDatabaseTransactionBeforeHttpCall() {
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            org.assertj.core.api.Assertions.assertThatIllegalStateException()
                    .isThrownBy(() -> client.getCheckoutState("payment-test", "store-test"));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4500.5", "\"4500\"", "null"})
    void malformedAmountDoesNotGetCoerced(String amount) {
        server.expect(requestTo(URL)).andRespond(withSuccess(PAID.replace("4500", amount), MediaType.APPLICATION_JSON));
        assertLookupFails(PaymentErrorCode.LOOKUP_UNAVAILABLE);
    }

    private void assertLookupFails(PaymentErrorCode expected) {
        assertThatExceptionOfType(BusinessException.class)
                .isThrownBy(() -> client.getPaidPayment("payment-test", "store-test"))
                .satisfies(error -> assertThat(error.errorCode()).isEqualTo(expected));
        server.verify();
    }

    private PortOnePaymentClient.PaidPayment paidWithMethod(String methodJson) {
        server.expect(requestTo(URL)).andRespond(withSuccess(
                PAID.replace("{\"type\":\"CARD\"}", methodJson), MediaType.APPLICATION_JSON));
        var payment = client.getPaidPayment("payment-test", "store-test");
        server.verify();
        return payment;
    }
}
