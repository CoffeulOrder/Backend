package com.coffeul.order.presentation;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.coffeul.payment.api.PaymentCancellationApi;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;
import java.util.List;

/** MS-18 응답 data. aheadCount · rejectReason은 해당 없을 때 null이다. */
public record OrderDetailResponse(Long orderId, String orderCode, String status, Store store, Short pickupNo,
                                   Long aheadCount, boolean cancelable, List<Line> items,
                                   int subtotalAmount, int discountAmount, int totalAmount,
                                   String rejectReason, Timeline timeline, String refundStatus,
                                   String rejectReasonDetail,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) String fulfillmentType,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) PaymentCancellationApi.RefundSummary refund,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime pickupDeadline,
                                   boolean appReview) {

    @Schema(requiredProperties = {"storeId", "name"})
    public record Store(Long storeId, String name) {
    }

    /**
     * menuId · optionItemIds는 재주문용이다. optionItemIds는 options와 같은 순서이고, 영수증에는 담지 않는다.
     * 둘 다 없을 수 있으므로 필수 속성에 넣지 않는다.
     */
    @Schema(name = "CustomerOrderLine", requiredProperties = {"menuName", "options", "unitPrice", "quantity", "lineAmount"})
    public record Line(String menuName, List<String> options, int unitPrice, int quantity, int lineAmount,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Long menuId,
                       @JsonInclude(JsonInclude.Include.NON_NULL) List<Long> optionItemIds) {
    }

    public record Timeline(OffsetDateTime placedAt, OffsetDateTime acceptedAt, OffsetDateTime makingAt,
                            OffsetDateTime readyAt, OffsetDateTime completedAt, OffsetDateTime canceledAt,
                            OffsetDateTime rejectedAt,
                            @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime autoCanceledAt,
                            @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime unclaimedAt,
                            @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime partiallyRefundedAt,
                            @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime refundedAt) {
    }
}
