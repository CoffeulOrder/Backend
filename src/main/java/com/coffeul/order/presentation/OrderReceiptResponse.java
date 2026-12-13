package com.coffeul.order.presentation;

import com.coffeul.payment.api.PaymentStatusApi.ReceiptApproval;
import com.coffeul.store.api.StoreQueryApi.ReceiptSeller;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;
import java.util.List;

@JsonInclude(JsonInclude.Include.ALWAYS)
@Schema(requiredProperties = {"orderId", "orderCode", "status", "store", "pickupNo", "seller", "items",
        "subtotalAmount", "discountAmount", "paidAmount", "refundedAmount", "refundStatus", "payment"})
public record OrderReceiptResponse(Long orderId, String orderCode, String status, OrderDetailResponse.Store store,
                                   @Schema(types = {"integer", "null"}, format = "int32") Short pickupNo,
                                   ReceiptSeller seller, List<OrderDetailResponse.Line> items,
                                   int subtotalAmount, int discountAmount, int paidAmount,
                                   @Schema(description = "성공한 환불 금액의 누적 합계") int refundedAmount,
                                   @Schema(types = {"string", "null"}, description = "최신 환불 요청 상태(REQUESTED, SUCCEEDED, FAILED). 환불 요청이 없으면 null입니다.")
                                   String refundStatus, Payment payment) {

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(name = "OrderReceiptPayment", requiredProperties = {"method", "methodCode", "easyPayProvider",
            "maskedCardNumber", "installmentMonths", "approvalNumber", "approvedAt"})
    public record Payment(@Schema(description = "고객에게 표시할 결제수단 이름", types = {"string", "null"}) String method,
                          @Schema(description = "저장된 PG 결제수단 코드", types = {"string", "null"}) String methodCode,
                          @Schema(types = {"string", "null"}) String easyPayProvider,
                          @Schema(types = {"string", "null"}) String maskedCardNumber,
                          @Schema(types = {"integer", "null"}, format = "int32", description = "0은 일시불, null은 기록 없음") Integer installmentMonths,
                          @Schema(types = {"string", "null"}) String approvalNumber,
                          OffsetDateTime approvedAt) {
        static Payment from(ReceiptApproval approval, OffsetDateTime approvedAt) {
            return new Payment(displayMethod(approval.method(), approval.easyPayProvider()), approval.method(),
                    approval.easyPayProvider(), approval.maskedCardNumber(), approval.installmentMonths(),
                    approval.approvalNumber(), approvedAt);
        }

        private static String displayMethod(String method, String provider) {
            if (method == null || method.isBlank()) return null;
            return switch (method) {
                case "APP_REVIEW" -> "테스트 결제(청구 없음)";
                case "PaymentMethodCard", "CARD" -> "카드 결제";
                case "PaymentMethodEasyPay", "EASY_PAY" -> switch (provider) {
                    case "KAKAOPAY" -> "카카오페이";
                    case "NAVERPAY" -> "네이버페이";
                    case "TOSSPAY" -> "토스페이";
                    case null, default -> "간편결제";
                };
                default -> "기타 결제";
            };
        }
    }
}
