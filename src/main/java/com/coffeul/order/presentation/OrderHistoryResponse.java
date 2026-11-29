package com.coffeul.order.presentation;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

public record OrderHistoryResponse(LocalDate businessDate, Summary summary, List<Item> orders) {

    public record Summary(long completed, long canceled, long rejected, long inProgress, long autoCanceled) {
    }

    public record Item(Long orderId, Short pickupNo, String status, int totalAmount, String itemSummary,
                        OffsetDateTime placedAt, OffsetDateTime completedAt, String customerName,
                        List<LineItem> items, OffsetDateTime acceptedAt, OffsetDateTime makingAt,
                        OffsetDateTime readyAt, OffsetDateTime canceledAt, OffsetDateTime rejectedAt,
                        OffsetDateTime processedAt, String rejectReason, String rejectReasonDetail,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String fulfillmentType,
                        @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime autoCanceledAt) {
    }

    public record LineItem(String menuName, List<String> options, int unitPrice, int quantity, int lineAmount) {
    }
}
