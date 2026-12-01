package com.coffeul.payment.api;

import java.util.Optional;
import java.time.Instant;

/** 주문 취소 트랜잭션에서 전액 환불 요청을 저장한다. */
public interface PaymentCancellationApi {

    Cancellation requestCustomerCancellation(Long orderId, int amount);

    Cancellation requestStaffRejection(Long orderId, int amount, String reason);

    Cancellation requestExpiredPayment(Long orderId, int amount);

    Cancellation requestOrderRequestTimeout(Long orderId, int amount, String reason);

    Cancellation requestUnplaceablePayment(Long orderId, int amount, String reason);

    Optional<Cancellation> findByOrderId(Long orderId);

    Optional<RefundSummary> findSummary(Long orderId);

    record Cancellation(long cancellationId, String status, int amount) {
    }

    record RefundSummary(long refundId, String status, int amount, int refundedAmount, int pendingAmount,
                         int remainingAmount, boolean hasFailedRefund, String reason, String customerMemo,
                         Instant succeededAt) { }
}
