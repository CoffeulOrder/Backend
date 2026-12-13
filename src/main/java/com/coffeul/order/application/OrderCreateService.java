package com.coffeul.order.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.member.api.MemberStatusApi;
import com.coffeul.menu.api.MenuItemView;
import com.coffeul.menu.api.MenuQueryApi;
import com.coffeul.order.domain.InvalidOptionSelectionException;
import com.coffeul.order.domain.LinePricing;
import com.coffeul.order.domain.MenuSelectionValidator;
import com.coffeul.order.domain.Order;
import com.coffeul.order.domain.OrderAmountOverflowException;
import com.coffeul.order.domain.OrderLine;
import com.coffeul.order.domain.OrderLineOption;
import com.coffeul.order.domain.OrderStatusHistory;
import com.coffeul.order.infrastructure.OrderLineOptionRepository;
import com.coffeul.order.infrastructure.OrderLineRepository;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.order.infrastructure.OrderStatusHistoryRepository;
import com.coffeul.order.presentation.OrderCreateRequest;
import com.coffeul.order.presentation.OrderCreateResponse;
import com.coffeul.payment.api.PaymentAttemptView;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.api.PaymentPreparationApi;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StoreQueryApi;
import com.coffeul.store.api.StoreView;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MS-16(주문 생성) 기준 구현.
 * 기본 가짜 어댑터는 응답만 계산한다. dev 결제 흐름을 명시적으로 켜면 가짜 결제 시도를 함께 저장한다.
 * memberId는 컨트롤러에서 검증한 고객 토큰의 주체다.
 */
@Service
public class OrderCreateService {

    private final StoreQueryApi storeQueryApi;
    private final MenuQueryApi menuQueryApi;
    private final PaymentPreparationApi paymentPreparationApi;
    private final MemberStatusApi memberStatusApi;
    private final OrderRepository orderRepository;
    private final OrderLineRepository orderLineRepository;
    private final OrderLineOptionRepository orderLineOptionRepository;
    private final OrderStatusHistoryRepository orderStatusHistoryRepository;
    private final OrderPaymentPlacement placement;
    private final long paymentExpireMinutes;

    public OrderCreateService(StoreQueryApi storeQueryApi,
                               MenuQueryApi menuQueryApi,
                               PaymentPreparationApi paymentPreparationApi,
                               MemberStatusApi memberStatusApi,
                               OrderRepository orderRepository,
                               OrderLineRepository orderLineRepository,
                               OrderLineOptionRepository orderLineOptionRepository,
                               OrderStatusHistoryRepository orderStatusHistoryRepository,
                               OrderPaymentPlacement placement,
                               @Value("${coffeul.order.payment-expire-minutes:20}") long paymentExpireMinutes) {
        this.storeQueryApi = storeQueryApi;
        this.menuQueryApi = menuQueryApi;
        this.paymentPreparationApi = paymentPreparationApi;
        this.memberStatusApi = memberStatusApi;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.orderLineOptionRepository = orderLineOptionRepository;
        this.orderStatusHistoryRepository = orderStatusHistoryRepository;
        this.placement = placement;
        this.paymentExpireMinutes = paymentExpireMinutes;
    }

    public record Result(OrderCreateResponse body, boolean created) {
    }

    @Transactional
    public Result create(Long memberId, String idempotencyKey, OrderCreateRequest request) {
        request = normalizeFulfillment(request);
        if (request.items() == null || request.items().isEmpty()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, "메뉴를 하나 이상 담아주세요.",
                    List.of(new ApiResponse.FieldError("items", "메뉴를 하나 이상 담아주세요.")));
        }
        if (request.items().size() > 20) {
            throw BusinessException.withData(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED,
                    OrderErrorCode.QUANTITY_LIMIT_EXCEEDED.message(), Map.of("maxQuantityPerItem", 20, "maxItems", 20));
        }
        if (!Boolean.TRUE.equals(request.withdrawalLimitAgreed())) {
            throw new BusinessException(OrderErrorCode.WITHDRAWAL_LIMIT_NOT_AGREED);
        }

        // 재요청이어도 유효한 access 토큰만으로 정지·탈퇴 계정의 주문에 접근할 수 없게 한다.
        if (!memberStatusApi.isActive(memberId)) {
            throw new BusinessException(OrderErrorCode.MEMBER_NOT_USABLE);
        }

        String requestHash = RequestHash.of(request);
        Optional<Order> existing = orderRepository.findByMemberIdAndIdempotencyKey(memberId, idempotencyKey);
        if (existing.isPresent()) {
            return new Result(replay(existing.get(), request), false);
        }

        StoreView store = storeQueryApi.findForCustomer(request.storeId(), memberId)
                .orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
        if (!store.isOpen()) {
            throw BusinessException.withData(StoreErrorCode.NOT_ACCEPTING_ORDERS,
                    StoreErrorCode.NOT_ACCEPTING_ORDERS.message(), Map.of("storeStatus", store.status()));
        }

        // 금액 컬럼이 모두 INT라 옵션 합·단가·줄 금액·주문 합계가 int를 넘으면 감긴 값으로 결제가 열린다 — 저장 전에 거절한다.
        List<LineDraft> drafts;
        int subtotal = 0;
        try {
            drafts = buildDrafts(store, request.items());
            for (LineDraft draft : drafts) {
                subtotal = LinePricing.addToSubtotal(subtotal, draft.lineAmount());
            }
        } catch (OrderAmountOverflowException e) {
            throw new BusinessException(OrderErrorCode.AMOUNT_TOO_LARGE);
        }

        String orderCode = OrderCodeGenerator.generate();
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(paymentExpireMinutes * 60);

        Order order = Order.create(orderCode, memberId, store.id(), store.schoolId(), subtotal, 0,
                null, request.fulfillmentType(), now, store.commissionRate(), idempotencyKey, requestHash, expiresAt);
        if (store.appReview()) order.markForAppReview();
        order = orderRepository.save(order);
        orderStatusHistoryRepository.save(OrderStatusHistory.created(order.getId(), Order.STATUS_PENDING_PAYMENT, memberId));

        List<OrderCreateResponse.LineItem> echoLines = persistLinesAndBuildEcho(order.getId(), drafts);

        PaymentAttemptView payment = paymentPreparationApi.prepareFirstAttempt(
                order.getId(), order.getStoreId(), orderCode, order.getTotalAmount());
        if (store.appReview()) {
            // 심사용 주문은 실제 PG를 호출하지 않고 로컬에서 즉시 승인된 상태로만 접수한다.
            if (!PaymentAttemptView.APP_REVIEW_PROVIDER.equals(payment.pgProvider())) {
                throw new BusinessException(PaymentErrorCode.SETUP_NOT_READY);
            }
            placement.place(order, now, "APP_REVIEW_AUTO_APPROVED");
        }
        String orderName = drafts.size() == 1
                ? drafts.get(0).menu().name()
                : drafts.get(0).menu().name() + " 외 " + (drafts.size() - 1) + "건";

        OrderCreateResponse response = new OrderCreateResponse(order.getId(), orderCode, order.getStatus(),
                OffsetDateTime.ofInstant(expiresAt, ZoneOffset.of("+09:00")), echoLines,
                order.getSubtotalAmount(), order.getDiscountAmount(), order.getTotalAmount(),
                new OrderCreateResponse.PaymentInfo(payment.attemptNo(), payment.pgProvider(), payment.pgOrderId(),
                        orderName, order.getTotalAmount(), payment.clientKey(), payment.portOne()), order.getFulfillmentType(),
                order.isAppReview());
        return new Result(response, true);
    }

    private OrderCreateRequest normalizeFulfillment(OrderCreateRequest request) {
        String explicit = request.fulfillmentType();
        if (explicit != null && !Order.FULFILLMENT_DINE_IN.equals(explicit)
                && !Order.FULFILLMENT_TAKEOUT.equals(explicit)) {
            throw invalidFulfillment("fulfillmentType", "수령방법은 DINE_IN 또는 TAKEOUT으로 입력해주세요.");
        }
        var legacyMemo = request.legacyRequestMemo();
        if (legacyMemo != null && !legacyMemo.isNull() && !legacyMemo.isTextual()) {
            throw invalidFulfillment("requestMemo", "구버전 수령방법 정보는 문자열로 입력해주세요.");
        }
        String legacyType = legacyMemo == null || legacyMemo.isNull() ? null
                : Order.fulfillmentTypeFromLegacyMemo(legacyMemo.textValue());
        if (explicit != null && legacyType != null && !explicit.equals(legacyType)) {
            throw invalidFulfillment("fulfillmentType", "수령방법과 구버전 수령방법 정보가 일치하지 않아요.");
        }
        // 자유 메모는 이후 저장·해시·응답 경로에 넘기지 않는다.
        return new OrderCreateRequest(request.storeId(), request.items(),
                explicit == null ? legacyType : explicit, request.withdrawalLimitAgreed());
    }

    private BusinessException invalidFulfillment(String field, String reason) {
        return new BusinessException(CommonErrorCode.VALIDATION_FAILED, reason,
                List.of(new ApiResponse.FieldError(field, reason)));
    }

    private record LineDraft(MenuItemView menu, int quantity, int unitPrice, int lineAmount,
                             MenuSelectionValidator.Result selection) {
    }

    private List<LineDraft> buildDrafts(StoreView store, List<OrderCreateRequest.Item> items) {
        List<LineDraft> drafts = new ArrayList<>();
        List<Map<String, Object>> soldOut = new ArrayList<>();

        for (OrderCreateRequest.Item item : items) {
            MenuItemView menu = menuQueryApi.findMenuItem(store.id(), item.menuId())
                    .orElseThrow(() -> new BusinessException(OrderErrorCode.MENU_NOT_FOUND));

            if (menu.soldOut()) {
                soldOut.add(Map.of("menuId", menu.id(), "name", menu.name()));
                continue;
            }
            if (item.quantity() == null || item.quantity() < 1 || item.quantity() > 20) {
                throw BusinessException.withData(OrderErrorCode.QUANTITY_LIMIT_EXCEEDED,
                        OrderErrorCode.QUANTITY_LIMIT_EXCEEDED.message(), Map.of("maxQuantityPerItem", 20, "maxItems", 20));
            }

            MenuSelectionValidator.Result selection;
            try {
                selection = MenuSelectionValidator.validate(menu,
                        item.optionItemIds() == null ? List.of() : item.optionItemIds());
            } catch (InvalidOptionSelectionException e) {
                throw BusinessException.withData(OrderErrorCode.INVALID_OPTION_SELECTION,
                        OrderErrorCode.INVALID_OPTION_SELECTION.message(),
                        Map.of("menuId", menu.id(), "optionGroup", e.optionGroupName() == null ? "" : e.optionGroupName()));
            }
            int unitPrice = LinePricing.unitPrice(menu.basePrice(), selection.optionPriceDeltaSum());
            drafts.add(new LineDraft(menu, item.quantity(), unitPrice,
                    LinePricing.lineAmount(unitPrice, item.quantity()), selection));
        }

        if (!soldOut.isEmpty()) {
            throw BusinessException.withData(OrderErrorCode.SOLD_OUT, OrderErrorCode.SOLD_OUT.message(),
                    Map.of("soldOutItems", soldOut));
        }
        return drafts;
    }

    private List<OrderCreateResponse.LineItem> persistLinesAndBuildEcho(Long orderId, List<LineDraft> drafts) {
        List<OrderCreateResponse.LineItem> echo = new ArrayList<>();
        for (LineDraft draft : drafts) {
            OrderLine line = OrderLine.of(orderId, draft.menu().id(), draft.menu().name(),
                    draft.menu().basePrice(), draft.unitPrice(), draft.quantity());
            line = orderLineRepository.save(line);

            List<String> optionNames = new ArrayList<>();
            for (MenuSelectionValidator.SelectedOption option : draft.selection().selectedOptions()) {
                orderLineOptionRepository.save(OrderLineOption.of(line.getId(), option.optionItemId(),
                        option.groupName(), option.itemName(), option.priceDelta()));
                optionNames.add(option.itemName());
            }
            echo.add(new OrderCreateResponse.LineItem(draft.menu().name(), optionNames, draft.unitPrice(),
                    draft.quantity(), draft.lineAmount()));
        }
        return echo;
    }

    /** 같은 Idempotency-Key로 재요청 — 같은 해시면 기존 주문을 그대로 돌려주고, 다르면 OD010. */
    private OrderCreateResponse replay(Order order, OrderCreateRequest request) {
        if (!RequestHash.matches(request, order)) {
            throw new BusinessException(OrderErrorCode.IDEMPOTENCY_CONFLICT);
        }
        List<OrderLine> lines = orderLineRepository.findByOrderId(order.getId());
        List<OrderCreateResponse.LineItem> echoLines = lines.stream()
                .map(line -> new OrderCreateResponse.LineItem(
                        line.getMenuNameSnapshot(),
                        orderLineOptionRepository.findByOrderLineId(line.getId()).stream()
                                .map(OrderLineOption::getOptionItemNameSnapshot).toList(),
                        line.getUnitPrice(), line.getQuantity(), line.getLineAmount()))
                .toList();

        // 준비 포트가 같은 첫 시도를 반환한다. dev 영속화 모드는 기존 행을 재사용한다.
        PaymentAttemptView payment = paymentPreparationApi.replayFirstAttempt(
                order.getId(), order.getStoreId(), order.getOrderCode(), order.getTotalAmount());
        String orderName = lines.isEmpty() ? "" : lines.size() == 1
                ? lines.get(0).getMenuNameSnapshot()
                : lines.get(0).getMenuNameSnapshot() + " 외 " + (lines.size() - 1) + "건";

        return new OrderCreateResponse(order.getId(), order.getOrderCode(), order.getStatus(),
                OffsetDateTime.ofInstant(order.getExpiresAt(), ZoneOffset.of("+09:00")), echoLines,
                order.getSubtotalAmount(), order.getDiscountAmount(), order.getTotalAmount(),
                new OrderCreateResponse.PaymentInfo(payment.attemptNo(), payment.pgProvider(), payment.pgOrderId(),
                        orderName, order.getTotalAmount(), payment.clientKey(), payment.portOne()), order.getFulfillmentType(),
                order.isAppReview());
    }
}
