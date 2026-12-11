package com.coffeul.order.application;

import com.coffeul.order.api.OrderAheadCountChangedEvent;
import com.coffeul.order.api.OrderReadyEvent;
import com.coffeul.order.domain.Order;
import org.springframework.context.ApplicationEventPublisher;

final class OrderReadyEvents {

    private OrderReadyEvents() {
    }

    static void publish(ApplicationEventPublisher events, Order order) {
        events.publishEvent(new OrderReadyEvent(order.getId(), order.getStoreId(), order.getMemberId(), order.getPickupNo()));
        events.publishEvent(new OrderAheadCountChangedEvent(order.getId(), order.getStoreId(), order.getPlacedAt()));
    }
}
