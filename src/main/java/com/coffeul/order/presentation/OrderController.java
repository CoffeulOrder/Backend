package com.coffeul.order.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.order.application.OrderCreateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * MS-16 주문 생성. 회원은 검증된 Bearer 토큰으로 식별한다.
 */
@RestController
public class OrderController {

    private final OrderCreateService orderCreateService;

    public OrderController(OrderCreateService orderCreateService) {
        this.orderCreateService = orderCreateService;
    }

    @PostMapping("/api/v1/orders")
    @Operation(summary = "주문 생성 (MS-16)")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
                    description = "입력·정책 위반 — 메뉴 누락 (C001), 옵션 선택 오류 (OD003), 수량 초과 (OD004), "
                            + "주문 취소 제한 미동의 (OD007), 단가·줄 금액·합계가 int 범위를 넘는 주문 금액 (OD012)")
    })
    public ResponseEntity<ApiResponse<OrderCreateResponse>> create(
            AuthUser authUser,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody OrderCreateRequest request) {
        if (authUser.type() != AuthUser.SubjectType.MEMBER || authUser.role() != AuthUser.Role.CUSTOMER) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        OrderCreateService.Result result = orderCreateService.create(authUser.id(), idempotencyKey, request);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        String message = result.created() ? "주문을 만들었어요. 결제를 진행해주세요." : "이미 만든 주문이에요.";
        return ResponseEntity.status(status).body(ApiResponse.success(message, result.body()));
    }
}
