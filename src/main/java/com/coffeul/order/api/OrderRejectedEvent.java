package com.coffeul.order.api;

/** 직원이 주문을 거절했을 때 발행한다. reason은 매장 거절 사유 코드다. */
public record OrderRejectedEvent(long orderId, long memberId, String reason) {
}
