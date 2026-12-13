package com.coffeul.order.api;

/** PG 성공으로 전액 환불이 확정됐을 때 발행한다. amount는 누적 성공 환불액이다. */
public record OrderRefundedEvent(long orderId, long memberId, int amount) {
}
