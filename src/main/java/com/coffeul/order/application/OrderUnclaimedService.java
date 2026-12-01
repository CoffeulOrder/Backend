package com.coffeul.order.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.order.domain.Order;
import com.coffeul.order.domain.OrderStatusHistory;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.order.infrastructure.OrderStatusHistoryRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

/** 주문의 보관 기한이 지난 미수령 주문을 직원이 직접 정리한다. 결제·환불은 변경하지 않는다. */
@Service
public class OrderUnclaimedService {

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final OrderStaffReadAccess access;
    private final Clock clock;

    public OrderUnclaimedService(OrderRepository orders, OrderStatusHistoryRepository history,
                                 OrderStaffReadAccess access, ObjectProvider<Clock> clocks) {
        this.orders = orders;
        this.history = history;
        this.access = access;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    @Transactional
    public Order cleanup(AuthUser staff, Long orderId) {
        if (staff.type() != AuthUser.SubjectType.STAFF
                || (staff.role() != AuthUser.Role.STAFF && staff.role() != AuthUser.Role.OWNER)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        Order order = orders.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
        // 잠금 대기 중 바뀐 계정·배정을 이전 RR 스냅샷으로 판정하지 않는다.
        access.requireActiveStaff(staff);
        access.checkStore(staff, order.getStoreId());

        // 정리 후 환불 상태가 바뀐 경우에도 과거 버튼의 재전송으로 상태를 되돌리지 않는다.
        if (order.getUnclaimedAt() != null) {
            return order;
        }
        Instant now = clock.instant();
        if (!order.isUnclaimedDue(now)) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("currentStatus", order.getStatus());
            if (order.getCleanupAvailableAt() != null) {
                data.put("cleanupAvailableAt", OffsetDateTime.ofInstant(
                        order.getCleanupAvailableAt(), ZoneOffset.ofHours(9)));
            }
            String message = Order.STATUS_READY.equals(order.getStatus())
                    ? "픽업 보관 시간이 지난 뒤 정리할 수 있어요."
                    : OrderErrorCode.INVALID_TRANSITION.message();
            throw BusinessException.withData(OrderErrorCode.INVALID_TRANSITION, message, data);
        }
        order.markUnclaimed(now);
        orders.save(order);
        history.save(OrderStatusHistory.transitioned(orderId, Order.STATUS_READY, Order.STATUS_UNCLAIMED,
                "STAFF", staff.id(), "미수령 정리"));
        return order;
    }
}
