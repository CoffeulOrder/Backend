package com.coffeul.order.application;

import com.coffeul.order.api.OrderAheadCountChangedEvent;
import com.coffeul.order.domain.Order;
import com.coffeul.order.domain.OrderStatusHistory;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.order.infrastructure.OrderStatusHistoryRepository;
import com.coffeul.payment.api.PaymentCancellationApi;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

@Service
public class OrderRequestTimeoutService {

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final PaymentCancellationApi refunds;
    private final ApplicationEventPublisher eventPublisher;

    public OrderRequestTimeoutService(OrderRepository orders, OrderStatusHistoryRepository history,
                                      PaymentCancellationApi refunds, ApplicationEventPublisher eventPublisher) {
        this.orders = orders;
        this.history = history;
        this.refunds = refunds;
        this.eventPublisher = eventPublisher;
    }

    /** 주문 → 결제 잠금 순서. 외부 PG 호출 없이 상태·이력·환불 요청만 원자적으로 저장한다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean cancelIfOverdue(Long orderId, Instant now) {
        Objects.requireNonNull(now, "now");
        Order order = orders.findByIdForUpdate(orderId).orElse(null);
        if (order == null || !order.isRequestTimeoutDue(now)) {
            return false;
        }
        String reason = timeoutReason(order);
        order.autoCancelRequested(now);
        order.scheduleAppReviewStep(now);
        refunds.requestOrderRequestTimeout(orderId, order.getTotalAmount(), reason);
        orders.save(order);
        history.save(OrderStatusHistory.transitioned(orderId, Order.STATUS_REQUESTED, Order.STATUS_AUTO_CANCELED,
                "SYSTEM", null, reason));
        eventPublisher.publishEvent(
                new OrderAheadCountChangedEvent(order.getId(), order.getStoreId(), order.getPlacedAt()));
        return true;
    }

    private String timeoutReason(Order order) {
        long seconds = Duration.between(order.getPlacedAt(), order.getRequestDeadlineAt()).toSeconds();
        String duration = seconds % 60 == 0 ? (seconds / 60) + "분" : seconds + "초";
        return "접수 대기 " + duration + " 초과";
    }
}
