package com.coffeul.order.api;

import java.time.Instant;

/** 주문이 대기열에서 빠질 때 고객 주문 상세 조회를 갱신하기 위한 내부 이벤트. */
public record OrderAheadCountChangedEvent(Long orderId, Long storeId, Instant placedAt) {
}
