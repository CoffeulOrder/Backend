package com.coffeul.payment.api;

import java.time.Instant;

/** payment가 정의하고 order가 구현한다. 환불 성공도 주문 → 결제 잠금 순서를 유지한다. */
public interface RefundOrderStatePort {
    void lockForRefund(Long orderId);

    void staffRefundSucceeded(Long orderId, Long staffId, int refundedAmount, int originalAmount,
                              String reason, Instant now);
}
