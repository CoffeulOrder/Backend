package com.coffeul.order.infrastructure;

import com.coffeul.common.error.BusinessException;
import com.coffeul.order.api.OrderRefundedEvent;
import com.coffeul.order.application.OrderErrorCode;
import com.coffeul.order.domain.Order;
import com.coffeul.order.domain.OrderStatusHistory;
import com.coffeul.payment.api.RefundOrderStatePort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Component
public class RefundOrderStateAdapter implements RefundOrderStatePort {
    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final ApplicationEventPublisher events;

    public RefundOrderStateAdapter(OrderRepository orders, OrderStatusHistoryRepository history,
                                   ApplicationEventPublisher events) {
        this.orders = orders;
        this.history = history;
        this.events = events;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForRefund(Long orderId) {
        orders.findByIdForUpdate(orderId).orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void staffRefundSucceeded(Long orderId, Long staffId, int refundedAmount, int originalAmount,
                                     String reason, Instant now) {
        Order order = orders.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
        String from = order.getStatus();
        boolean fullRefund = refundedAmount == originalAmount;
        order.recordStaffRefund(now, fullRefund);
        orders.save(order);
        history.save(OrderStatusHistory.transitioned(orderId, from, order.getStatus(), "STAFF", staffId, reason));
        if (fullRefund) {
            events.publishEvent(new OrderRefundedEvent(order.getId(), order.getMemberId(), refundedAmount));
        }
    }
}
