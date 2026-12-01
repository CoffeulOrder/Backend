package com.coffeul.order.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.member.api.MemberNameApi;
import com.coffeul.order.domain.Order;
import com.coffeul.order.domain.OrderStatusHistory;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.order.infrastructure.OrderStatusHistoryRepository;
import com.coffeul.payment.api.PaymentCancellationApi;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

@Service
public class OrderStaffDetailService {

    private static final Set<String> STAFF_VISIBLE_STATUSES = Set.of(
            Order.STATUS_REQUESTED, Order.STATUS_ACCEPTED, Order.STATUS_MAKING, Order.STATUS_READY,
            Order.STATUS_COMPLETED, Order.STATUS_CANCELED, Order.STATUS_REJECTED, Order.STATUS_AUTO_CANCELED,
            Order.STATUS_UNCLAIMED, Order.STATUS_PARTIALLY_REFUNDED, Order.STATUS_REFUNDED);

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final OrderStaffItemsReader itemsReader;
    private final MemberNameApi memberNames;
    private final PaymentCancellationApi refunds;
    private final OrderStaffReadAccess access;

    public OrderStaffDetailService(OrderRepository orders, OrderStatusHistoryRepository history,
                                   OrderStaffItemsReader itemsReader, MemberNameApi memberNames,
                                   PaymentCancellationApi refunds, OrderStaffReadAccess access) {
        this.orders = orders;
        this.history = history;
        this.itemsReader = itemsReader;
        this.memberNames = memberNames;
        this.refunds = refunds;
        this.access = access;
    }

    public record Detail(Order order, String customerName, List<OrderStaffItemsReader.Line> items,
                         List<OrderStatusHistory> history, String refundStatus, PaymentCancellationApi.RefundSummary refund) {
    }

    @Transactional(readOnly = true)
    public Detail detail(AuthUser staff, Long orderId) {
        access.requireActiveStaff(staff);
        Order order = orders.findById(orderId)
                .filter(found -> STAFF_VISIBLE_STATUSES.contains(found.getStatus()))
                .orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
        access.checkStore(staff, order.getStoreId());
        String customerName = memberNames.findNamesByIds(List.of(order.getMemberId())).get(order.getMemberId());
        if (customerName == null) {
            throw new IllegalStateException("주문의 고객 이름을 찾을 수 없다.");
        }
        List<OrderStaffItemsReader.Line> items = itemsReader.read(List.of(orderId)).getOrDefault(orderId, List.of());
        var refund = refunds.findSummary(orderId).orElse(null);
        String refundStatus = refund == null ? null : refund.status();
        return new Detail(order, customerName, items, history.findByOrderIdOrderByCreatedAtAscIdAsc(orderId), refundStatus, refund);
    }
}
