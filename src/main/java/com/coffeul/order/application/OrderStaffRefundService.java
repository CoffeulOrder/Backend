package com.coffeul.order.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.order.domain.Order;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.payment.api.StaffRefundApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

@Service
public class OrderStaffRefundService {
    private static final Set<String> VISIBLE = Set.of(Order.STATUS_REQUESTED, Order.STATUS_ACCEPTED, Order.STATUS_MAKING,
            Order.STATUS_READY, Order.STATUS_COMPLETED, Order.STATUS_UNCLAIMED, Order.STATUS_PARTIALLY_REFUNDED,
            Order.STATUS_REFUNDED, Order.STATUS_CANCELED, Order.STATUS_AUTO_CANCELED, Order.STATUS_REJECTED);
    private static final Set<String> REFUNDABLE = Set.of(Order.STATUS_COMPLETED, Order.STATUS_UNCLAIMED,
            Order.STATUS_PARTIALLY_REFUNDED);
    private final OrderRepository orders;
    private final OrderStaffReadAccess access;
    private final StaffRefundApi refunds;
    private final Clock clock;

    public OrderStaffRefundService(OrderRepository orders, OrderStaffReadAccess access, StaffRefundApi refunds,
                                    ObjectProvider<Clock> clocks) {
        this.orders = orders;
        this.access = access;
        this.refunds = refunds;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    public record View(Order order, StaffRefundApi.Summary summary, boolean canRefund) { }
    public record Result(View view, StaffRefundApi.Submission refund) { }

    @Transactional(readOnly = true)
    public View inspect(AuthUser staff, Long orderId) {
        access.requireActiveStaff(staff);
        return inspectOrder(staff, orderId);
    }

    @Transactional(readOnly = true)
    public View inspectForAdminWeb(AuthUser operator, Long orderId) {
        access.requireActiveRefundOperator(operator);
        return inspectOrder(operator, orderId);
    }

    private View inspectOrder(AuthUser staff, Long orderId) {
        Order order = visible(orders.findById(orderId).orElse(null));
        access.checkStore(staff, order.getStoreId());
        return view(order, refunds.inspect(orderId, order.getReadyAt(), clock.instant()));
    }

    @Transactional
    public Result request(AuthUser staff, Long orderId, int amount, String reason, String memo, String key) {
        // RR 스냅샷을 주문 잠금 이전에 열면 직전 요청의 환불 행을 놓칠 수 있다.
        if (staff.type() != AuthUser.SubjectType.STAFF
                || (staff.role() != AuthUser.Role.STAFF && staff.role() != AuthUser.Role.OWNER)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        Order order = visible(orders.findByIdForUpdate(orderId).orElse(null));
        access.requireActiveStaff(staff);
        access.checkStore(staff, order.getStoreId());
        requireRefundable(order, () -> refunds.hasRequest(orderId, key));
        var now = clock.instant();
        var result = refunds.request(orderId, staff.id(), amount, reason, memo, key, order.getReadyAt(), now);
        return new Result(view(order, refunds.inspect(orderId, order.getReadyAt(), now)), result);
    }

    @Transactional
    public Result cancelForAdminWeb(AuthUser operator, Long orderId, String reason, String memo, String key) {
        if (operator.type() != AuthUser.SubjectType.STAFF
                || (operator.role() != AuthUser.Role.ADMIN && operator.role() != AuthUser.Role.OWNER
                    && operator.role() != AuthUser.Role.STAFF)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        Order order = visible(orders.findByIdForUpdate(orderId).orElse(null));
        access.requireActiveRefundOperator(operator);
        access.checkStore(operator, order.getStoreId());
        requireRefundable(order, () -> refunds.hasRemainingRefundRequest(orderId, key));
        var now = clock.instant();
        var result = refunds.refundRemaining(orderId, operator.id(), reason, memo, key, order.getReadyAt(), now);
        return new Result(view(order, refunds.inspect(orderId, order.getReadyAt(), now)), result);
    }

    private void requireRefundable(Order order, BooleanSupplier hasPreviousRequest) {
        if (!REFUNDABLE.contains(order.getStatus())
                && !(Order.STATUS_REFUNDED.equals(order.getStatus()) && hasPreviousRequest.getAsBoolean())) {
            throw BusinessException.withData(OrderErrorCode.INVALID_TRANSITION,
                    OrderErrorCode.INVALID_TRANSITION.message(), Map.of("currentStatus", order.getStatus()));
        }
    }

    private Order visible(Order order) {
        if (order == null || !VISIBLE.contains(order.getStatus())) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        return order;
    }

    private View view(Order order, StaffRefundApi.Summary summary) {
        boolean canRefund = REFUNDABLE.contains(order.getStatus()) && summary.withinWindow()
                && !summary.hasFailedRefund() && summary.pendingAmount() == 0 && summary.remainingAmount() > 0;
        return new View(order, summary, canRefund);
    }
}
