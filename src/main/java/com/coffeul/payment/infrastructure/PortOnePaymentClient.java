package com.coffeul.payment.infrastructure;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.api.PortOnePaymentApi.ReceiptMetadata;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

@Component
@ConditionalOnProperty(name = "coffeul.payment.gateway", havingValue = "portone")
public class PortOnePaymentClient {
    private final RestClient client;

    @Autowired
    public PortOnePaymentClient(RestClient.Builder builder, @Value("${coffeul.payment.portone.api-secret:}") String apiSecret) {
        this(configure(builder.requestFactory(requestFactory()), apiSecret).build());
    }

    PortOnePaymentClient(RestClient client) {
        this.client = client;
    }

    static RestClient.Builder configure(RestClient.Builder builder, String apiSecret) {
        Assert.hasText(apiSecret, "coffeul.payment.portone.api-secret is required for the portone gateway");
        return builder.baseUrl("https://api.portone.io")
                .defaultHeader(HttpHeaders.AUTHORIZATION, "PortOne " + apiSecret)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
    }

    private static JdkClientHttpRequestFactory requestFactory() {
        var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }

    public record PaidPayment(String paymentId, String transactionId, String storeId, String channelKey,
                              String provider, String version, String currency, long totalAmount,
                              String method, Instant paidAt, String channelType, ReceiptMetadata receiptMetadata) {
        public PaidPayment(String paymentId, String transactionId, String storeId, String channelKey,
                           String provider, String version, String currency, long totalAmount,
                           String method, Instant paidAt, String channelType) {
            this(paymentId, transactionId, storeId, channelKey, provider, version, currency, totalAmount, method,
                    paidAt, channelType, ReceiptMetadata.NONE);
        }

        public PaidPayment(String paymentId, String transactionId, String storeId, String channelKey,
                           String provider, String version, String currency, long totalAmount,
                           String method, Instant paidAt) {
            this(paymentId, transactionId, storeId, channelKey, provider, version, currency, totalAmount, method, paidAt, null);
        }
    }

    public record CheckoutState(String status, String paymentId, String storeId, String channelKey,
                                String provider, String version, String currency, long totalAmount, String channelType) {
        public CheckoutState(String status, String paymentId, String storeId, String channelKey,
                             String provider, String version, String currency, long totalAmount) {
            this(status, paymentId, storeId, channelKey, provider, version, currency, totalAmount, null);
        }
    }

    /** 상태만 확인한다. READY/FAILED를 결제 승인으로 해석하지 않는다. */
    public Optional<CheckoutState> getCheckoutState(String paymentId, String storeId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("RETRY_LOOKUP_REQUIRES_NO_TRANSACTION");
        }
        try {
            JsonNode body = client.get().uri("/payments/{paymentId}?storeId={storeId}", paymentId, storeId)
                    .retrieve()
                    .onStatus(status -> status.value() == 404, (request, response) -> {
                        throw new BusinessException(PaymentErrorCode.NOT_PAID);
                    })
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
                    }).body(JsonNode.class);
            if (body == null) throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
            JsonNode channel = body.path("channel");
            return Optional.of(new CheckoutState(requiredText(body, "status"), requiredText(body, "id"),
                    requiredText(body, "storeId"), requiredText(channel, "key"), requiredText(channel, "pgProvider"),
                    requiredText(body, "version"), requiredText(body, "currency"), requiredAmount(body.path("amount"), "total"),
                    channel.path("type").textValue()));
        } catch (BusinessException error) {
            if (error.errorCode() == PaymentErrorCode.NOT_PAID) return Optional.empty();
            throw error;
        } catch (RestClientException error) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
    }

    public PaidPayment getPaidPayment(String paymentId, String storeId) {
        try {
            JsonNode body = client.get().uri("/payments/{paymentId}?storeId={storeId}", paymentId, storeId)
                    .retrieve()
                    .onStatus(status -> status.value() == 404, (request, response) -> {
                        throw new BusinessException(PaymentErrorCode.NOT_PAID);
                    })
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
                    })
                    .body(JsonNode.class);
            if (body == null || !body.path("status").isTextual()) {
                throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
            }
            if (!"PAID".equals(body.path("status").textValue())) {
                throw new BusinessException(PaymentErrorCode.NOT_PAID);
            }
            return readPaidPayment(body);
        } catch (RestClientException | DateTimeParseException e) {
            // PG 원문에는 구매자 정보가 포함될 수 있으므로 응답이나 예외 본문을 노출하지 않는다.
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
    }

    public record CancellationPayment(String paymentId, String transactionId, String storeId,
                                      String channelKey, int amount) { }

    /** Full refund only. A successful POST alone is insufficient proof of completion. */
    public boolean cancelFullPayment(CancellationPayment payment, String idempotencyKey) {
        return cancelFullPayment(payment, idempotencyKey, "CUSTOMER", "고객 요청");
    }

    public boolean cancelFullPayment(CancellationPayment payment, String idempotencyKey,
                                     String requester, String reason) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("CANCEL_IO_REQUIRES_NO_TRANSACTION");
        }
        if (payment.amount() <= 0 || !hasText(payment.paymentId()) || !hasText(payment.transactionId())
                || !hasText(payment.storeId()) || !hasText(payment.channelKey())
                || idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9_-]{16,256}")
                || !("CUSTOMER".equals(requester) || "ADMIN".equals(requester))
                || !hasText(reason) || reason.length() > 200) {
            throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        }
        try {
            JsonNode before = getCancellationPayment(payment);
            if (fullyCancelled(before, payment)) {
                return true;
            }
            requireUncancelledPayment(before);
            // An asynchronous cancellation already exists. Poll it without creating another request.
            if (hasPendingCancellation(before, payment.amount())) {
                return false;
            }
            JsonNode result = client.post().uri("/payments/{paymentId}/cancel", payment.paymentId())
                    .header("Idempotency-Key", "\"" + idempotencyKey + "\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("storeId", payment.storeId(), "reason", reason, "requester", requester,
                            "amount", payment.amount(), "currentCancellableAmount", payment.amount()))
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
                    }).body(JsonNode.class);
            if (result == null) {
                throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
            }
            JsonNode cancellation = result.path("cancellation");
            String status = cancellation.path("status").textValue();
            if (!"SUCCEEDED".equals(status) && !"REQUESTED".equals(status)) {
                throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
            }
            if (requiredAmount(cancellation, "totalAmount") != payment.amount()) {
                throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
            }
            requiredText(cancellation, "id");
            // Also covers eventual consistency: a still-PAID response stays retryable.
            JsonNode after = getCancellationPayment(payment);
            if (fullyCancelled(after, payment)) {
                return true;
            }
            requireUncancelledPayment(after);
            return false;
        } catch (RestClientException e) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
    }

    /** 직원 환불은 저장된 요청 금액·이전 잔액을 같은 키로 재전송하고, 해당 취소 ID까지 확인한다. */
    public boolean cancelAmount(CancellationPayment payment, String idempotencyKey,
                                int cancelAmount, int expectedCancellableAmount) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("CANCEL_IO_REQUIRES_NO_TRANSACTION");
        }
        if (payment == null || !hasText(payment.paymentId()) || !hasText(payment.transactionId())
                || !hasText(payment.storeId()) || !hasText(payment.channelKey())
                || idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9_-]{16,256}")) {
            throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        }
        if (payment.amount() <= 0 || cancelAmount <= 0 || cancelAmount > expectedCancellableAmount
                || expectedCancellableAmount > payment.amount()) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
        long previousCancelled = (long) payment.amount() - expectedCancellableAmount;
        long expectedCancelled = previousCancelled + cancelAmount;
        try {
            PartialCancellationState before = partialCancellationState(getCancellationPayment(payment), payment);
            requireExpectedCancellationBalance(before.cancelled(), previousCancelled, expectedCancelled);

            // 잔액이 이미 감소했어도 합계만 보고 성공시키지 않는다. 같은 키의 응답에서 취소 ID를 복구한다.
            // 키 캐시가 만료됐다면 저장된 이전 잔액이 새 취소를 막아 이중 환불을 방지한다.
            JsonNode result = client.post().uri("/payments/{paymentId}/cancel", payment.paymentId())
                    .header("Idempotency-Key", "\"" + idempotencyKey + "\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("storeId", payment.storeId(), "reason", "매장 환불 요청", "requester", "ADMIN",
                            "amount", cancelAmount, "currentCancellableAmount", expectedCancellableAmount))
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        PaymentErrorCode code = PaymentErrorCode.LOOKUP_UNAVAILABLE;
                        if (response.getStatusCode().is4xxClientError()) {
                            try {
                                JsonNode error = new ObjectMapper().readTree(response.getBody());
                                String type = error == null ? null : error.path("type").textValue();
                                if ("CANCELLABLE_AMOUNT_CONSISTENCY_BROKEN".equals(type)
                                        || "CANCEL_AMOUNT_EXCEEDS_CANCELLABLE_AMOUNT".equals(type)) {
                                    code = PaymentErrorCode.AMOUNT_MISMATCH;
                                } else if ("PAYMENT_ALREADY_CANCELLED".equals(type)
                                        || "INVALID_REQUEST".equals(type)
                                        || "MAX_CANCEL_COUNT_REACHED".equals(type)) {
                                    code = PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH;
                                }
                            } catch (IOException ignored) {
                                // 본문·파싱 예외는 보관하거나 출력하지 않고 고정 오류만 반환한다.
                            }
                        }
                        throw new BusinessException(code);
                    }).body(JsonNode.class);
            if (result == null) {
                throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
            }
            JsonNode cancellation = result.path("cancellation");
            String cancellationId = requiredText(cancellation, "id");
            String cancellationStatus = requiredText(cancellation, "status");
            if (requiredAmount(cancellation, "totalAmount") != cancelAmount) {
                throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
            }
            requireCancellationStatus(cancellationStatus);
            if ("FAILED".equals(cancellationStatus)) {
                throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
            }

            PartialCancellationState after = partialCancellationState(getCancellationPayment(payment), payment);
            requireExpectedCancellationBalance(after.cancelled(), previousCancelled, expectedCancelled);
            PartialCancellation evidence = after.cancellations().get(cancellationId);
            if (evidence == null) {
                // 조회 반영이 늦거나 다른 취소만 보이는 경우에는 이 요청을 성공으로 단정하지 않는다.
                return false;
            }
            if (evidence.amount() != cancelAmount) {
                throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
            }
            if ("FAILED".equals(evidence.status())) {
                throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
            }
            return "SUCCEEDED".equals(evidence.status()) && after.cancelled() == expectedCancelled;
        } catch (RestClientException error) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
    }

    private record PartialCancellation(String status, long amount) { }

    private record PartialCancellationState(long cancelled, Map<String, PartialCancellation> cancellations) { }

    private PartialCancellationState partialCancellationState(JsonNode body, CancellationPayment payment) {
        String status = requiredText(body, "status");
        long cancelled = requiredAmount(body.path("amount"), "cancelled");
        if (cancelled > payment.amount()) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
        if (!("PAID".equals(status) || "PARTIAL_CANCELLED".equals(status) || "CANCELLED".equals(status))) {
            throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        }
        if (("PAID".equals(status) && cancelled != 0)
                || ("PARTIAL_CANCELLED".equals(status) && (cancelled == 0 || cancelled == payment.amount()))
                || ("CANCELLED".equals(status) && cancelled != payment.amount())) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
        JsonNode entries = body.path("cancellations");
        if (entries.isMissingNode() || entries.isNull()) {
            if (cancelled != 0) {
                throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
            }
            return new PartialCancellationState(cancelled, Map.of());
        }
        if (!entries.isArray()) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
        Map<String, PartialCancellation> cancellations = new LinkedHashMap<>();
        long succeededTotal = 0;
        for (JsonNode entry : entries) {
            String id = requiredText(entry, "id");
            String entryStatus = requiredText(entry, "status");
            requireCancellationStatus(entryStatus);
            long amount = requiredAmount(entry, "totalAmount");
            if (cancellations.put(id, new PartialCancellation(entryStatus, amount)) != null) {
                throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
            }
            if ("SUCCEEDED".equals(entryStatus)) {
                if (amount > payment.amount() - succeededTotal) {
                    throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
                }
                succeededTotal += amount;
            }
        }
        if (succeededTotal != cancelled) {
            // 합계와 내역 중 한쪽만 먼저 반영된 응답은 다시 조회한다.
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
        return new PartialCancellationState(cancelled, Map.copyOf(cancellations));
    }

    private void requireCancellationStatus(String status) {
        if (!("SUCCEEDED".equals(status) || "REQUESTED".equals(status) || "FAILED".equals(status))) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
    }

    private void requireExpectedCancellationBalance(long cancelled, long previousCancelled, long expectedCancelled) {
        if (cancelled != previousCancelled && cancelled != expectedCancelled) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
    }

    private JsonNode getCancellationPayment(CancellationPayment expected) {
        JsonNode body = client.get().uri("/payments/{paymentId}?storeId={storeId}",
                        expected.paymentId(), expected.storeId())
                .retrieve().onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                    throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
                }).body(JsonNode.class);
        if (body == null) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
        JsonNode channel = body.path("channel");
        if (!expected.paymentId().equals(requiredText(body, "id"))
                || !expected.transactionId().equals(requiredText(body, "transactionId"))
                || !expected.storeId().equals(requiredText(body, "storeId"))
                || !expected.channelKey().equals(requiredText(channel, "key"))
                || !"INICIS_V2".equals(requiredText(channel, "pgProvider"))
                || !"V2".equals(requiredText(body, "version"))
                || !"KRW".equals(requiredText(body, "currency"))) {
            throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        }
        if (requiredAmount(body.path("amount"), "total") != expected.amount()) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
        return body;
    }

    private boolean fullyCancelled(JsonNode body, CancellationPayment payment) {
        if (!"CANCELLED".equals(body.path("status").textValue())) {
            return false;
        }
        if (requiredAmount(body.path("amount"), "cancelled") != payment.amount()) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
        return true;
    }

    private void requireUncancelledPayment(JsonNode body) {
        if (!"PAID".equals(body.path("status").textValue())) {
            throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        }
        if (requiredAmount(body.path("amount"), "cancelled") != 0) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
    }

    private boolean hasPendingCancellation(JsonNode body, int amount) {
        for (JsonNode cancellation : body.path("cancellations")) {
            if ("REQUESTED".equals(cancellation.path("status").textValue())) {
                if (requiredAmount(cancellation, "totalAmount") != amount) {
                    throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
                }
                return true;
            }
        }
        return false;
    }

    private long requiredAmount(JsonNode body, String key) {
        JsonNode amount = body.path(key);
        if (!amount.isIntegralNumber() || !amount.canConvertToLong() || amount.longValue() < 0) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
        return amount.longValue();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private PaidPayment readPaidPayment(JsonNode body) {
        JsonNode total = body.path("amount").path("total");
        if (!total.isIntegralNumber() || !total.canConvertToLong()) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
        JsonNode channel = body.path("channel");
        JsonNode method = body.path("method");
        return new PaidPayment(requiredText(body, "id"), requiredText(body, "transactionId"),
                requiredText(body, "storeId"), requiredText(channel, "key"), requiredText(channel, "pgProvider"),
                requiredText(body, "version"), requiredText(body, "currency"), total.longValue(),
                method.path("type").textValue(), Instant.parse(requiredText(body, "paidAt")),
                channel.path("type").textValue(), receiptMetadata(method));
    }

    private ReceiptMetadata receiptMetadata(JsonNode method) {
        String type = method.path("type").textValue();
        boolean easyPay = "PaymentMethodEasyPay".equals(type) || "EASY_PAY".equals(type);
        String easyPayProvider = easyPay ? method.path("provider").textValue() : null;
        JsonNode cardMethod = easyPay ? method.path("easyPayMethod") : method;
        String cardType = cardMethod.path("type").textValue();
        if (!"PaymentMethodCard".equals(cardType) && !"CARD".equals(cardType)) {
            return new ReceiptMetadata(null, null, null, easyPayProvider);
        }

        JsonNode month = cardMethod.path("installment").path("month");
        Integer months = month.isIntegralNumber() && month.canConvertToInt() ? month.intValue() : null;
        JsonNode card = cardMethod.path("card");
        String number = card.path("number").textValue();
        return new ReceiptMetadata(cardLastFour(number), months, cardMethod.path("approvalNumber").textValue(),
                easyPayProvider, cardBin(card.path("bin").textValue(), number), card.path("issuer").textValue());
    }

    /** PortOne의 bin 필드를 우선하고, 없으면 마스킹된 번호 앞쪽의 연속 숫자에서 최대 6자리만 취한다. */
    private String cardBin(String bin, String number) {
        if (bin != null && bin.matches("[0-9]{6,8}")) return bin;
        if (number == null) return null;
        String compact = number.replace("-", "").replace(" ", "");
        if (compact.length() > 19 || !compact.matches("[0-9*]+")) return null;
        int leadingDigits = 0;
        while (leadingDigits < compact.length() && Character.isDigit(compact.charAt(leadingDigits))) leadingDigits++;
        return leadingDigits >= 6 ? compact.substring(0, 6) : null;
    }

    private String cardLastFour(String number) {
        if (number == null) return null;
        String compact = number.replace("-", "").replace(" ", "");
        // PG may shorten a masked number to ****1234. A bare four-digit value is ambiguous.
        if (compact.length() > 19 || !compact.matches("[0-9*]*[0-9]{4}")
                || (compact.indexOf('*') < 0 && compact.length() < 12)) {
            return null;
        }
        return compact.substring(compact.length() - 4);
    }

    private String requiredText(JsonNode node, String key) {
        String value = node.path(key).textValue();
        if (value == null || value.isBlank()) {
            throw new BusinessException(PaymentErrorCode.LOOKUP_UNAVAILABLE);
        }
        return value;
    }
}
