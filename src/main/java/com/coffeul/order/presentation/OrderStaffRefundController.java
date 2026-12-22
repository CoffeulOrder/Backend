package com.coffeul.order.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.order.application.OrderStaffRefundService;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.io.IOException;

@RestController
public class OrderStaffRefundController {
    private final OrderStaffRefundService service;

    public OrderStaffRefundController(OrderStaffRefundService service) { this.service = service; }

    public record Request(@JsonDeserialize(using = AmountDeserializer.class) @Positive int amount,
                          @NotBlank @Size(max = 200) String reason,
                          @Size(max = 200) String customerMemo) { }

    public record CancelRequest(@NotBlank @Size(max = 200) String reason,
                                @Size(max = 200) String customerMemo) { }

    public static class AmountDeserializer extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "amount는 정수여야 해요.");
            }
            return parser.getIntValue();
        }
    }
    public record Summary(Long orderId, String status, OffsetDateTime approvedAt, OffsetDateTime readyAt, int policyHours,
                          OffsetDateTime refundableUntil, int totalAmount, int refundedAmount, int pendingAmount,
                          int remainingAmount, boolean canRefund, boolean hasFailedRefund, String latestRefundStatus) { }
    public record Response(Long orderId, String status, long refundId, String refundStatus, int amount,
                           String reason, String customerMemo, Summary summary) { }

    @GetMapping("/api/v1/staff/orders/{orderId}/refund")
    public ApiResponse<Summary> get(AuthUser staff, @PathVariable Long orderId) {
        return ApiResponse.success("환불 가능 여부를 확인했어요.", summary(service.inspect(staff, orderId)));
    }

    @PostMapping("/api/v1/staff/orders/{orderId}/refund")
    public ResponseEntity<ApiResponse<Response>> refund(AuthUser staff, @PathVariable Long orderId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody Request request) {
        return refundResponse(orderId, service.request(staff, orderId, request.amount(), request.reason(),
                request.customerMemo(), key));
    }

    @GetMapping("/api/v1/admin/orders/{orderId}/cancel")
    public ApiResponse<Summary> checkAdminCancellation(@Parameter(hidden = true) AuthUser operator,
                                                       @PathVariable Long orderId) {
        return ApiResponse.success("취소 가능 여부를 확인했어요.", summary(service.inspectForAdminWeb(operator, orderId)));
    }

    @PostMapping("/api/v1/admin/orders/{orderId}/cancel")
    public ResponseEntity<ApiResponse<Response>> cancelFromAdminWeb(@Parameter(hidden = true) AuthUser operator,
            @PathVariable Long orderId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody CancelRequest request) {
        return refundResponse(orderId, service.cancelForAdminWeb(operator, orderId, request.reason(),
                request.customerMemo(), key));
    }

    private ResponseEntity<ApiResponse<Response>> refundResponse(Long orderId, OrderStaffRefundService.Result result) {
        var refund = result.refund();
        HttpStatus status = "REQUESTED".equals(refund.refundStatus()) ? HttpStatus.ACCEPTED : HttpStatus.OK;
        String message = switch (refund.refundStatus()) {
            case "SUCCEEDED" -> "환불을 처리했어요.";
            case "FAILED" -> "환불 처리에 확인이 필요해요.";
            default -> "환불을 처리하고 있어요.";
        };
        var response = new Response(orderId, result.view().order().getStatus(), refund.refundId(), refund.refundStatus(),
                refund.amount(), refund.reason(), refund.customerMemo(), summary(result.view()));
        return ResponseEntity.status(status).body(new ApiResponse<>(OffsetDateTime.now(), status.value(), "SUCCESS",
                message, response, null));
    }

    private Summary summary(OrderStaffRefundService.View view) {
        var summary = view.summary();
        return new Summary(view.order().getId(), view.order().getStatus(), toKst(summary.approvedAt()), toKst(summary.readyAt()),
                summary.policyHours(), toKst(summary.refundableUntil()), summary.totalAmount(), summary.refundedAmount(),
                summary.pendingAmount(), summary.remainingAmount(), view.canRefund(), summary.hasFailedRefund(),
                summary.latestRefundStatus());
    }

    private OffsetDateTime toKst(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.ofHours(9));
    }
}
