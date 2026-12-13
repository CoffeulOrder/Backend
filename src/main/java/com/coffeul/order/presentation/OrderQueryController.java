package com.coffeul.order.presentation;

import com.coffeul.auth.api.AuthenticatedAccess;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.order.application.OrderQueryService;
import com.coffeul.order.application.OrderQueryService.ListFilter;
import com.coffeul.order.domain.Order;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * MS-17(내 주문 목록) · MS-18(주문 상세 · 대기 건수) — 고객앱.
 * 인증은 MS-16과 동일하게 AuthUser(Bearer 토큰)로 받는다.
 */
@RestController
@SecurityScheme(name = "customerBearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class OrderQueryController {

    private static final ZoneOffset KST = ZoneOffset.of("+09:00");
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;

    private final OrderQueryService orderQueryService;
    private final OrderAheadEventStream orderAheadEventStream;

    public OrderQueryController(OrderQueryService orderQueryService, OrderAheadEventStream orderAheadEventStream) {
        this.orderQueryService = orderQueryService;
        this.orderAheadEventStream = orderAheadEventStream;
    }

    @GetMapping("/api/v1/orders")
    public ApiResponse<OrderListResponse> list(AuthUser authUser,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size,
                                                @Parameter(description = "ALL은 만료 주문 제외, ACTIVE는 접수~픽업 대기, HISTORY는 완료·고객 취소·자동 취소·거절",
                                                        schema = @Schema(allowableValues = {"ALL", "ACTIVE", "HISTORY"}, defaultValue = "ALL"))
                                                @RequestParam(required = false) String filter) {
        Long memberId = customerId(authUser);
        validatePaging(page, size);

        OrderQueryService.ListResult result = orderQueryService.listMine(memberId, page, size, parseFilter(filter));
        List<OrderListResponse.Item> content = result.content().stream()
                .map(item -> new OrderListResponse.Item(item.orderId(), item.orderCode(), item.storeName(),
                        item.status(), item.pickupNo(), item.itemSummary(), item.totalAmount(), toKst(item.placedAt()),
                        item.appReview()))
                .toList();
        return ApiResponse.success("주문 내역을 불러왔어요.",
                new OrderListResponse(content, result.page(), result.size(), result.hasNext()));
    }

    @GetMapping("/api/v1/orders/{orderId}")
    public ApiResponse<OrderDetailResponse> detail(AuthUser authUser, @PathVariable Long orderId) {
        OrderQueryService.Detail detail = orderQueryService.detail(customerId(authUser), orderId);
        Order order = detail.order();

        List<OrderDetailResponse.Line> items = detail.items().stream()
                .map(line -> new OrderDetailResponse.Line(line.menuName(), line.options(), line.unitPrice(),
                        line.quantity(), line.lineAmount(), line.menuId(), line.optionItemIds()))
                .toList();
        OrderDetailResponse.Timeline timeline = new OrderDetailResponse.Timeline(
                toKst(order.getPlacedAt()), toKst(order.getAcceptedAt()), toKst(order.getMakingAt()),
                toKst(order.getReadyAt()), toKst(order.getCompletedAt()), toKst(order.getCanceledAt()),
                toKst(order.getRejectedAt()), toKst(order.getAutoCanceledAt()), toKst(order.getUnclaimedAt()),
                toKst(order.getPartiallyRefundedAt()), toKst(order.getRefundedAt()));

        return ApiResponse.success("주문을 불러왔어요.", new OrderDetailResponse(
                order.getId(), order.getOrderCode(), order.getStatus(),
                new OrderDetailResponse.Store(order.getStoreId(), detail.storeName()), order.getPickupNo(),
                detail.aheadCount(), detail.cancelable(), items,
                order.getSubtotalAmount(), order.getDiscountAmount(), order.getTotalAmount(),
                order.getRejectReasonCode(), timeline, detail.refundStatus(), order.getRejectReasonDetail(),
                order.getFulfillmentType(), detail.refund(),
                Order.STATUS_READY.equals(order.getStatus()) ? toKst(order.getCleanupAvailableAt()) : null,
                order.isAppReview()));
    }

    @Operation(summary = "본인 주문 영수증 조회",
            description = "저장된 승인 내역과 주문 항목을 반환합니다. 보관된 값이 없는 승인 정보는 null입니다.",
            security = @SecurityRequirement(name = "customerBearer"))
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "영수증 조회 성공",
                    useReturnTypeSchema = true,
                    headers = @Header(name = HttpHeaders.CACHE_CONTROL, required = true,
                            schema = @Schema(types = "string", allowableValues = "no-store"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "잘못된 주문 ID (C001)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "인증 누락 또는 유효하지 않은 토큰 (C002)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "고객 권한 없음 (C003) 또는 비활성 계정 (AUTH_005)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "없는 주문 또는 다른 고객의 주문 (OD005)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "승인된 결제 없음 (PY009)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ApiResponse.class)))
    })
    @GetMapping("/api/v1/orders/{orderId}/receipt")
    public ResponseEntity<ApiResponse<OrderReceiptResponse>> receipt(@Parameter(hidden = true) AuthUser authUser,
                                                                     @PathVariable Long orderId) {
        var receipt = orderQueryService.receipt(customerId(authUser), orderId);
        var order = receipt.order();
        var payment = receipt.payment();
        var store = new OrderDetailResponse.Store(receipt.store().storeId(), receipt.store().name());
        var items = receipt.items().stream()
                .map(line -> new OrderDetailResponse.Line(line.menuName(), line.options(), line.unitPrice(),
                        line.quantity(), line.lineAmount(), null, null))
                .toList();
        var body = new OrderReceiptResponse(order.getId(), order.getOrderCode(), order.getStatus(), store,
                order.getPickupNo(), receipt.store().seller(), items, order.getSubtotalAmount(), order.getDiscountAmount(),
                payment.amount(), receipt.refundedAmount(), receipt.refundStatus(),
                OrderReceiptResponse.Payment.from(payment, toKst(payment.approvedAt())));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("영수증을 불러왔어요.", body));
    }

    @GetMapping(value = "/api/v1/orders/{orderId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> aheadCountEvents(@Parameter(hidden = true) AuthenticatedAccess access,
                                                       @PathVariable Long orderId) {
        var target = orderQueryService.aheadCountTarget(customerId(access.user()), orderId);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .cacheControl(CacheControl.noStore())
                .body(orderAheadEventStream.open(target, access.expiresAt()));
    }

    /**
     * 이 조회 API의 권한은 CUSTOMER다. 직원 토큰(typ=STAFF)의 sub는 staff_account.id인데, 그대로 쓰면
     * 같은 숫자의 member.id로 남의 주문을 읽게 된다. 그래서 주체 종류를 먼저 확인한다(MemberController와 같은 방어).
     */
    private Long customerId(AuthUser authUser) {
        if (authUser.type() != AuthUser.SubjectType.MEMBER || authUser.role() != AuthUser.Role.CUSTOMER) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        return authUser.id();
    }

    private ListFilter parseFilter(String filter) {
        if (filter == null) {
            return ListFilter.ALL;
        }
        try {
            return ListFilter.valueOf(filter);
        } catch (IllegalArgumentException ex) {
            throw invalidListParameter("filter", "filter는 ALL, ACTIVE, HISTORY 중 하나로 입력해 주세요.");
        }
    }

    private void validatePaging(int page, int size) {
        if (page < 0) {
            throw invalidListParameter("page", "page는 0 이상이에요.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw invalidListParameter("size", "size는 1 이상 " + MAX_PAGE_SIZE + " 이하예요.");
        }
    }

    private BusinessException invalidListParameter(String field, String reason) {
        return new BusinessException(CommonErrorCode.VALIDATION_FAILED, reason,
                List.of(new ApiResponse.FieldError(field, reason)));
    }

    private OffsetDateTime toKst(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, KST);
    }
}
