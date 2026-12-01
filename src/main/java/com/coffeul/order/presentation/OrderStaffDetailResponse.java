package com.coffeul.order.presentation;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.coffeul.payment.api.PaymentCancellationApi;

import java.time.OffsetDateTime;
import java.util.List;

public record OrderStaffDetailResponse(Long orderId, String orderCode, Long storeId, String customerName,
                                      String status, Short pickupNo, int subtotalAmount, int discountAmount,
                                      int totalAmount, List<Line> items, Timeline timeline, List<History> history,
                                      String refundStatus, String rejectReason, String rejectReasonDetail,
                                      OffsetDateTime serverTime,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) String fulfillmentType,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) PaymentCancellationApi.RefundSummary refund) {

    public record Line(Long menuId, String menuName, List<String> options, int unitPrice, int quantity,
                       int lineAmount, List<Option> optionDetails) {
    }

    public record Option(Long optionItemId, String groupName, String name, int priceDelta) {
    }

    public record Timeline(OffsetDateTime placedAt, OffsetDateTime acceptedAt, OffsetDateTime makingAt,
                           OffsetDateTime readyAt, OffsetDateTime completedAt, OffsetDateTime canceledAt,
                           OffsetDateTime rejectedAt, OffsetDateTime expiredAt,
                           @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime autoCanceledAt,
                           @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime unclaimedAt,
                           @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime partiallyRefundedAt,
                           @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime refundedAt) {
    }

    public record History(String fromStatus, String toStatus, String actorType, String reason,
                          OffsetDateTime createdAt) {
    }
}
