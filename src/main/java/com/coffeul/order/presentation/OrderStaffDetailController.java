package com.coffeul.order.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.order.application.OrderStaffDetailService;
import com.coffeul.order.domain.Order;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@RestController
public class OrderStaffDetailController {

    private static final ZoneOffset KST = ZoneOffset.of("+09:00");

    private final OrderStaffDetailService service;

    public OrderStaffDetailController(OrderStaffDetailService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/staff/orders/{orderId}")
    public ApiResponse<OrderStaffDetailResponse> detail(AuthUser staff, @PathVariable Long orderId) {
        OrderStaffDetailService.Detail detail = service.detail(staff, orderId);
        Order order = detail.order();
        List<OrderStaffDetailResponse.Line> items = detail.items().stream()
                .map(line -> new OrderStaffDetailResponse.Line(line.menuId(), line.menuName(), line.options(),
                        line.unitPrice(), line.quantity(), line.lineAmount(), line.optionDetails().stream()
                        .map(option -> new OrderStaffDetailResponse.Option(option.optionItemId(), option.groupName(),
                                option.name(), option.priceDelta())).toList()))
                .toList();
        OrderStaffDetailResponse.Timeline timeline = new OrderStaffDetailResponse.Timeline(
                toKst(order.getPlacedAt()), toKst(order.getAcceptedAt()), toKst(order.getMakingAt()),
                toKst(order.getReadyAt()), toKst(order.getCompletedAt()), toKst(order.getCanceledAt()),
                toKst(order.getRejectedAt()), toKst(order.getExpiredAt()), toKst(order.getAutoCanceledAt()),
                toKst(order.getUnclaimedAt()), toKst(order.getPartiallyRefundedAt()), toKst(order.getRefundedAt()));
        List<OrderStaffDetailResponse.History> history = detail.history().stream()
                .map(entry -> new OrderStaffDetailResponse.History(entry.getFromStatus(), entry.getToStatus(),
                        entry.getActorType(), entry.getReason(), toKst(entry.getCreatedAt())))
                .toList();
        return ApiResponse.success("주문 상세를 불러왔어요.", new OrderStaffDetailResponse(
                order.getId(), order.getOrderCode(), order.getStoreId(), detail.customerName(), order.getStatus(),
                order.getPickupNo(), order.getSubtotalAmount(), order.getDiscountAmount(), order.getTotalAmount(),
                items, timeline, history, detail.refundStatus(), order.getRejectReasonCode(), order.getRejectReasonDetail(),
                toKst(Instant.now()), order.getFulfillmentType(), detail.refund()));
    }

    private OffsetDateTime toKst(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, KST);
    }
}
