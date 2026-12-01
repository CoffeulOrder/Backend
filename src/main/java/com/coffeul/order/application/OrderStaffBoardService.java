package com.coffeul.order.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.member.api.MemberNameApi;
import com.coffeul.order.domain.Order;
import com.coffeul.order.infrastructure.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** MS-20(진행 중 주문 목록) · MS-21(날짜별 주문 내역). */
@Service
public class OrderStaffBoardService {

    private static final List<String> IN_PROGRESS_STATUSES = List.of(
            Order.STATUS_REQUESTED, Order.STATUS_ACCEPTED, Order.STATUS_MAKING, Order.STATUS_READY);

    private final OrderRepository orderRepository;
    private final OrderStaffItemsReader itemsReader;
    private final MemberNameApi memberNames;
    private final OrderStaffReadAccess access;

    public OrderStaffBoardService(OrderRepository orderRepository, OrderStaffItemsReader itemsReader,
                                 MemberNameApi memberNames, OrderStaffReadAccess access) {
        this.orderRepository = orderRepository;
        this.itemsReader = itemsReader;
        this.memberNames = memberNames;
        this.access = access;
    }

    public record BoardLine(String menuName, List<String> options, int quantity) {
    }

    public record BoardOrder(Long orderId, String orderCode, Short pickupNo, String status, Instant placedAt,
                             List<BoardLine> items, String customerName, Instant acceptedAt, Instant readyAt,
                             int totalAmount, String fulfillmentType, Instant requestDeadlineAt, Instant cleanupAvailableAt) {
    }

    @Transactional(readOnly = true)
    public List<BoardOrder> listActive(AuthUser staff, Long storeId) {
        access.requireActiveStaff(staff);
        access.checkStore(staff, storeId);
        List<Order> orders = orderRepository.findByStoreIdAndStatusInOrderByPlacedAtAsc(storeId, IN_PROGRESS_STATUSES);
        Map<Long, List<OrderStaffItemsReader.Line>> items = readItems(orders);
        Map<Long, String> names = readNames(orders);
        return orders.stream().map(order -> new BoardOrder(order.getId(), order.getOrderCode(), order.getPickupNo(),
                order.getStatus(), order.getPlacedAt(), items.getOrDefault(order.getId(), List.of()).stream()
                        .map(line -> new BoardLine(line.menuName(), line.options(), line.quantity())).toList(),
                customerName(order, names), order.getAcceptedAt(), order.getReadyAt(), order.getTotalAmount(),
                order.getFulfillmentType(), Order.STATUS_REQUESTED.equals(order.getStatus()) ? order.getRequestDeadlineAt() : null,
                Order.STATUS_READY.equals(order.getStatus()) ? order.getCleanupAvailableAt() : null))
                .toList();
    }

    public record HistorySummary(long completed, long canceled, long rejected, long inProgress, long autoCanceled,
                                 long unclaimed, long partiallyRefunded, long refunded) {
    }

    public record HistoryLine(String menuName, List<String> options, int unitPrice, int quantity, int lineAmount) {
    }

    public record HistoryOrder(Long orderId, Short pickupNo, String status, int totalAmount, String itemSummary,
                               Instant placedAt, Instant completedAt, String customerName, List<HistoryLine> items,
                               Instant acceptedAt, Instant makingAt, Instant readyAt, Instant canceledAt,
                               Instant rejectedAt, Instant processedAt, String rejectReason, String rejectReasonDetail,
                               String fulfillmentType, Instant autoCanceledAt, Instant unclaimedAt,
                               Instant partiallyRefundedAt, Instant refundedAt) {
    }

    public record HistoryResult(HistorySummary summary, List<HistoryOrder> orders) {
    }

    @Transactional(readOnly = true)
    public HistoryResult listByDate(AuthUser staff, Long storeId, LocalDate businessDate) {
        access.requireActiveStaff(staff);
        access.checkStore(staff, storeId);
        List<Order> orders = orderRepository.findByStoreIdAndBusinessDate(storeId, businessDate);
        Map<Long, List<OrderStaffItemsReader.Line>> items = readItems(orders);
        Map<Long, String> names = readNames(orders);

        long completed = orders.stream().filter(o -> Order.STATUS_COMPLETED.equals(o.getStatus())).count();
        long canceled = orders.stream().filter(o -> Order.STATUS_CANCELED.equals(o.getStatus())).count();
        long rejected = orders.stream().filter(o -> Order.STATUS_REJECTED.equals(o.getStatus())).count();
        long inProgress = orders.stream().filter(o -> IN_PROGRESS_STATUSES.contains(o.getStatus())).count();
        long autoCanceled = orders.stream().filter(o -> Order.STATUS_AUTO_CANCELED.equals(o.getStatus())).count();
        long unclaimed = orders.stream().filter(o -> Order.STATUS_UNCLAIMED.equals(o.getStatus())).count();
        long partiallyRefunded = orders.stream().filter(o -> Order.STATUS_PARTIALLY_REFUNDED.equals(o.getStatus())).count();
        long refunded = orders.stream().filter(o -> Order.STATUS_REFUNDED.equals(o.getStatus())).count();

        List<HistoryOrder> history = orders.stream().map(order -> {
            List<OrderStaffItemsReader.Line> lines = items.getOrDefault(order.getId(), List.of());
            return new HistoryOrder(order.getId(), order.getPickupNo(), order.getStatus(), order.getTotalAmount(),
                    itemSummary(lines), order.getPlacedAt(), order.getCompletedAt(), customerName(order, names),
                    lines.stream().map(line -> new HistoryLine(line.menuName(), line.options(), line.unitPrice(),
                            line.quantity(), line.lineAmount())).toList(),
                    order.getAcceptedAt(), order.getMakingAt(), order.getReadyAt(), order.getCanceledAt(),
                    order.getRejectedAt(), processedAt(order), order.getRejectReasonCode(), order.getRejectReasonDetail(),
                    order.getFulfillmentType(), order.getAutoCanceledAt(), order.getUnclaimedAt(),
                    order.getPartiallyRefundedAt(), order.getRefundedAt());
        }).toList();
        return new HistoryResult(new HistorySummary(completed, canceled, rejected, inProgress, autoCanceled,
                unclaimed, partiallyRefunded, refunded), history);
    }

    private Map<Long, List<OrderStaffItemsReader.Line>> readItems(List<Order> orders) {
        return itemsReader.read(orders.stream().map(Order::getId).toList());
    }

    private Map<Long, String> readNames(List<Order> orders) {
        return orders.isEmpty() ? Map.of()
                : memberNames.findNamesByIds(orders.stream().map(Order::getMemberId).distinct().toList());
    }

    private String customerName(Order order, Map<Long, String> names) {
        String name = names.get(order.getMemberId());
        if (name == null) {
            throw new IllegalStateException("주문의 고객 이름을 찾을 수 없다.");
        }
        return name;
    }

    private String itemSummary(List<OrderStaffItemsReader.Line> lines) {
        if (lines.isEmpty()) {
            return "";
        }
        return lines.size() == 1 ? lines.get(0).menuName()
                : lines.get(0).menuName() + " 외 " + (lines.size() - 1) + "건";
    }

    private Instant processedAt(Order order) {
        return switch (order.getStatus()) {
            case Order.STATUS_COMPLETED -> order.getCompletedAt();
            case Order.STATUS_CANCELED -> order.getCanceledAt();
            case Order.STATUS_AUTO_CANCELED -> order.getAutoCanceledAt();
            case Order.STATUS_UNCLAIMED -> order.getUnclaimedAt();
            case Order.STATUS_PARTIALLY_REFUNDED -> order.getPartiallyRefundedAt();
            case Order.STATUS_REFUNDED -> order.getRefundedAt();
            case Order.STATUS_REJECTED -> order.getRejectedAt();
            case Order.STATUS_EXPIRED -> order.getExpiredAt();
            default -> null;
        };
    }
}
