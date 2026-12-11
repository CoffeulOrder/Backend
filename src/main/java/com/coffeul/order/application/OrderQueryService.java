package com.coffeul.order.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.member.api.MemberStatusApi;
import com.coffeul.order.domain.Order;
import com.coffeul.order.domain.OrderLine;
import com.coffeul.order.domain.OrderLineOption;
import com.coffeul.order.infrastructure.OrderLineOptionRepository;
import com.coffeul.order.infrastructure.OrderLineRepository;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.payment.api.PaymentCancellationApi;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.api.PaymentStatusApi;
import com.coffeul.store.api.StoreQueryApi;
import com.coffeul.store.api.StoreView;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MS-17(내 주문 목록) · MS-18(주문 상세 · 대기 건수) — 고객앱 주문 내역 · 주문 상태 화면.
 * 읽기 전용이다. 취소 · 거절이 채우는 컬럼(canceled_at · rejected_at · 거절 사유)은 읽기만 한다.
 */
@Service
public class OrderQueryService {

    /** MS-18 aheadCount가 세는 상태. 접수 후 아직 픽업 대기에 이르지 못한 주문(명세 memo). */
    private static final List<String> WAITING_STATUSES = List.of(
            Order.STATUS_REQUESTED, Order.STATUS_ACCEPTED, Order.STATUS_MAKING);

    private static final List<String> ACTIVE_STATUSES = List.of(
            Order.STATUS_REQUESTED, Order.STATUS_ACCEPTED, Order.STATUS_MAKING, Order.STATUS_READY);
    private static final List<String> HISTORY_STATUSES = List.of(
            Order.STATUS_COMPLETED, Order.STATUS_CANCELED, Order.STATUS_REJECTED, Order.STATUS_AUTO_CANCELED,
            Order.STATUS_UNCLAIMED, Order.STATUS_PARTIALLY_REFUNDED, Order.STATUS_REFUNDED);

    public enum ListFilter {
        ALL, ACTIVE, HISTORY
    }

    private final OrderRepository orderRepository;
    private final OrderLineRepository orderLineRepository;
    private final OrderLineOptionRepository orderLineOptionRepository;
    private final StoreQueryApi storeQueryApi;
    private final PaymentCancellationApi cancellations;
    private final PaymentStatusApi paymentStatuses;
    private final MemberStatusApi members;
    private final Clock clock;

    public OrderQueryService(OrderRepository orderRepository,
                              OrderLineRepository orderLineRepository,
                              OrderLineOptionRepository orderLineOptionRepository,
                              StoreQueryApi storeQueryApi, PaymentCancellationApi cancellations,
                              PaymentStatusApi paymentStatuses, MemberStatusApi members,
                              ObjectProvider<Clock> clocks) {
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.orderLineOptionRepository = orderLineOptionRepository;
        this.storeQueryApi = storeQueryApi;
        this.cancellations = cancellations;
        this.paymentStatuses = paymentStatuses;
        this.members = members;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    public record ListItem(Long orderId, String orderCode, String storeName, String status, Short pickupNo,
                            String itemSummary, int totalAmount, Instant placedAt, boolean appReview) {
    }

    public record ListResult(List<ListItem> content, int page, int size, boolean hasNext) {
    }

    /**
     * MS-17. 최신순. 기본 목록은 만료된 주문만 제외한다.
     * 홈은 ACTIVE, 지난 주문 화면은 HISTORY로 조회한다.
     */
    @Transactional(readOnly = true)
    public ListResult listMine(Long memberId, int page, int size, ListFilter filter) {
        // created_at이 같은 주문끼리도 순서가 흔들리지 않게 id를 함께 건다.
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Slice<Order> slice = switch (filter) {
            case ALL -> orderRepository.findByMemberIdAndStatusNot(memberId, Order.STATUS_EXPIRED, pageable);
            case ACTIVE -> orderRepository.findByMemberIdAndStatusIn(memberId, ACTIVE_STATUSES, pageable);
            case HISTORY -> orderRepository.findByMemberIdAndStatusIn(memberId, HISTORY_STATUSES, pageable);
        };

        Map<Long, String> storeNames = new HashMap<>();
        List<ListItem> content = slice.getContent().stream()
                .map(order -> new ListItem(order.getId(), order.getOrderCode(),
                        storeNames.computeIfAbsent(order.getStoreId(), this::storeNameOf),
                        order.getStatus(), order.getPickupNo(), itemSummaryOf(order.getId()),
                        order.getTotalAmount(), order.getPlacedAt(), order.isAppReview()))
                .toList();
        return new ListResult(content, page, size, slice.hasNext());
    }

    public record DetailLine(String menuName, List<String> options, int unitPrice, int quantity, int lineAmount,
                             Long menuId, List<Long> optionItemIds) {
    }

    public record Detail(Order order, String storeName, Long aheadCount, boolean cancelable, List<DetailLine> items,
                         String refundStatus, PaymentCancellationApi.RefundSummary refund) {
    }

    public record Receipt(Order order, StoreQueryApi.ReceiptStore store, List<DetailLine> items,
                          PaymentStatusApi.ReceiptApproval payment, int refundedAmount, String refundStatus) {
    }

    public record AheadCountTarget(Long orderId, Long storeId, Instant placedAt, boolean waiting) {
    }

    @Transactional(readOnly = true)
    public AheadCountTarget aheadCountTarget(Long memberId, Long orderId) {
        Order order = findOwnOrder(memberId, orderId);
        return new AheadCountTarget(order.getId(), order.getStoreId(), order.getPlacedAt(), hasAheadCount(order));
    }

    /** MS-18. 없는 주문과 남의 주문은 구분하지 않고 같은 404(OD005)로 답한다 — 남의 주문 존재를 드러내지 않는다. */
    @Transactional(readOnly = true)
    public Detail detail(Long memberId, Long orderId) {
        Order order = findOwnOrder(memberId, orderId);

        Long aheadCount = null;
        if (hasAheadCount(order)) {
            aheadCount = orderRepository.countByStoreIdAndStatusInAndPlacedAtLessThan(
                    order.getStoreId(), WAITING_STATUSES, order.getPlacedAt());
        }
        boolean cancelable = order.isCustomerCancelable(clock.instant());

        var refund = cancellations.findSummary(orderId).orElse(null);
        String refundStatus = refund == null ? null : refund.status();
        return new Detail(order, storeNameOf(order.getStoreId()), aheadCount, cancelable, linesOf(order.getId()), refundStatus, refund);
    }

    @Transactional(readOnly = true)
    public Receipt receipt(Long memberId, Long orderId) {
        if (!members.isActive(memberId)) {
            throw new BusinessException(OrderErrorCode.MEMBER_NOT_USABLE);
        }
        Order order = findOwnOrder(memberId, orderId);
        var payment = paymentStatuses.findApprovedForReceipt(orderId)
                .orElseThrow(() -> new BusinessException(PaymentErrorCode.NOT_PAID));
        var store = storeQueryApi.findReceiptStore(order.getStoreId())
                .orElseThrow(() -> new IllegalStateException("주문이 가리키는 매장이 없다: storeId=" + order.getStoreId()));
        var refund = cancellations.findSummary(orderId).orElse(null);
        return new Receipt(order, store, linesOf(orderId), payment,
                refund == null ? 0 : refund.refundedAmount(), refund == null ? null : refund.status());
    }

    private Order findOwnOrder(Long memberId, Long orderId) {
        return orderRepository.findById(orderId)
                .filter(order -> order.getMemberId().equals(memberId))
                .orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
    }

    private boolean hasAheadCount(Order order) {
        return WAITING_STATUSES.contains(order.getStatus()) && order.getPlacedAt() != null;
    }

    private String storeNameOf(Long storeId) {
        // orders.store_id는 FK라 없을 수 없다. 없다면 데이터가 깨진 것이니 조용히 넘기지 않고 드러낸다.
        return storeQueryApi.findById(storeId)
                .map(StoreView::name)
                .orElseThrow(() -> new IllegalStateException("주문이 가리키는 매장이 없다: storeId=" + storeId));
    }

    private List<DetailLine> linesOf(Long orderId) {
        return orderLineRepository.findByOrderIdOrderByIdAsc(orderId).stream()
                .map(this::detailLineOf)
                .toList();
    }

    private DetailLine detailLineOf(OrderLine line) {
        List<OrderLineOption> options = orderLineOptionRepository.findByOrderLineIdOrderByIdAsc(line.getId());
        return new DetailLine(line.getMenuNameSnapshot(),
                options.stream().map(OrderLineOption::getOptionItemNameSnapshot).toList(),
                line.getUnitPrice(), line.getQuantity(), line.getLineAmount(), line.getMenuItemId(),
                options.stream().map(OrderLineOption::getOptionItemId).toList());
    }

    /** "아메리카노 외 1건" — OrderStaffBoardService · OrderCreateService의 orderName과 같은 규칙. */
    private String itemSummaryOf(Long orderId) {
        List<OrderLine> lines = orderLineRepository.findByOrderIdOrderByIdAsc(orderId);
        if (lines.isEmpty()) {
            return "";
        }
        return lines.size() == 1
                ? lines.get(0).getMenuNameSnapshot()
                : lines.get(0).getMenuNameSnapshot() + " 외 " + (lines.size() - 1) + "건";
    }
}
