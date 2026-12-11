package com.coffeul.payment.api;

import java.time.Instant;

/** 직원 환불 정책과 누적 금액. 호출자는 주문 잠금과 직원·매장 권한을 먼저 확인한다. */
public interface StaffRefundApi {
    Summary inspect(Long orderId, Instant readyAt, Instant now);

    boolean hasRequest(Long orderId, String clientIdempotencyKey);

    boolean hasRemainingRefundRequest(Long orderId, String clientIdempotencyKey);

    Submission request(Long orderId, Long staffId, int amount, String reason, String customerMemo,
                       String clientIdempotencyKey, Instant readyAt, Instant now);

    Submission refundRemaining(Long orderId, Long staffId, String reason, String customerMemo,
                               String clientIdempotencyKey, Instant readyAt, Instant now);

    record Summary(Instant approvedAt, Instant readyAt, int policyHours, Instant refundableUntil, int totalAmount,
                   int refundedAmount, int pendingAmount, int remainingAmount, boolean withinWindow,
                   boolean hasFailedRefund, String latestRefundStatus) { }

    record Submission(long refundId, String refundStatus, int amount, String reason, String customerMemo) { }
}
