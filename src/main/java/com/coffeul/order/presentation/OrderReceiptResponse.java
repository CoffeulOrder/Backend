package com.coffeul.order.presentation;

import com.coffeul.store.api.StoreQueryApi.ReceiptSeller;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;
import java.util.List;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record OrderReceiptResponse(Long orderId, String orderCode, String status, OrderDetailResponse.Store store,
                                   @Schema(types = {"integer", "null"}, format = "int32") Short pickupNo,
                                   ReceiptSeller seller, List<OrderDetailResponse.Line> items,
                                   int subtotalAmount, int discountAmount, int paidAmount,
                                   @Schema(description = "성공한 환불의 합계") int refundedAmount,
                                   @Schema(types = {"string", "null"}) String refundStatus, Payment payment) {

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(name = "OrderReceiptPayment")
    public record Payment(@Schema(types = {"string", "null"}) String method,
                          @Schema(types = {"string", "null"}) String easyPayProvider,
                          @Schema(types = {"string", "null"}) String maskedCardNumber,
                          @Schema(types = {"integer", "null"}, format = "int32") Integer installmentMonths,
                          @Schema(types = {"string", "null"}) String approvalNumber,
                          OffsetDateTime approvedAt) {
    }
}
