package com.coffeul.order.domain;

import com.coffeul.store.api.PickupHoldPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

/** schema.sql `orders` 테이블 매핑. 상태 전이(MS-22~26·만료 작업)는 {@link #accept}류 메서드에만 둔다 — rules.py ORDER_RULES. */
@Entity
@Table(name = "orders")
public class Order {

    public static final String STATUS_PENDING_PAYMENT = "PENDING_PAYMENT";
    public static final String STATUS_REQUESTED = "REQUESTED";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_MAKING = "MAKING";
    public static final String STATUS_READY = "READY";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_CANCELED = "CANCELED";
    public static final String STATUS_AUTO_CANCELED = "AUTO_CANCELED";
    public static final String STATUS_UNCLAIMED = "UNCLAIMED";
    public static final String STATUS_PARTIALLY_REFUNDED = "PARTIALLY_REFUNDED";
    public static final String STATUS_REFUNDED = "REFUNDED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String FULFILLMENT_DINE_IN = "DINE_IN";
    public static final String FULFILLMENT_TAKEOUT = "TAKEOUT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_code", nullable = false, length = 30)
    private String orderCode;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "school_id", nullable = false)
    private Long schoolId;

    @Column(name = "status", nullable = false, length = 20)
    private String status = STATUS_PENDING_PAYMENT;

    @Column(name = "subtotal_amount", nullable = false)
    private int subtotalAmount;

    @Column(name = "discount_amount", nullable = false)
    private int discountAmount;

    @Column(name = "total_amount", nullable = false)
    private int totalAmount;

    @Column(name = "request_memo", length = 100)
    private String requestMemo;

    @Column(name = "fulfillment_type", length = 20)
    private String fulfillmentType;

    @Column(name = "withdrawal_limit_agreed_at", nullable = false)
    private Instant withdrawalLimitAgreedAt;

    @Column(name = "commission_rate_snapshot", nullable = false)
    private BigDecimal commissionRateSnapshot;

    @Column(name = "idempotency_key", nullable = false, length = 64)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, columnDefinition = "CHAR(64)")
    private String requestHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "business_date")
    private LocalDate businessDate;

    @Column(name = "pickup_no")
    private Short pickupNo;

    @Column(name = "placed_at")
    private Instant placedAt;

    @Column(name = "request_deadline_at")
    private Instant requestDeadlineAt;

    @Column(name = "app_review", nullable = false, updatable = false)
    private boolean appReview;

    @Column(name = "app_review_next_at")
    private Instant appReviewNextAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "making_at")
    private Instant makingAt;

    @Column(name = "ready_at")
    private Instant readyAt;

    @Column(name = "cleanup_available_at")
    private Instant cleanupAvailableAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "expired_at")
    private Instant expiredAt;

    /** 고객 취소(MS-19) 시 기록하는 시각. */
    @Column(name = "canceled_at")
    private Instant canceledAt;

    @Column(name = "auto_canceled_at")
    private Instant autoCanceledAt;

    @Column(name = "unclaimed_at")
    private Instant unclaimedAt;

    @Column(name = "partially_refunded_at")
    private Instant partiallyRefundedAt;

    @Column(name = "refunded_at")
    private Instant refundedAt;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "reject_reason_code", length = 30)
    private String rejectReasonCode;

    @Column(name = "reject_reason_detail", length = 200)
    private String rejectReasonDetail;

    /** DB 기본값(CURRENT_TIMESTAMP)이 채운다. 내 주문 목록의 정렬 기준(idx_orders_member_created). */
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    protected Order() {
    }

    public static Order create(String orderCode, Long memberId, Long storeId, Long schoolId,
                                int subtotalAmount, int discountAmount, String requestMemo,
                                Instant withdrawalLimitAgreedAt, BigDecimal commissionRateSnapshot,
                                String idempotencyKey, String requestHash, Instant expiresAt) {
        return create(orderCode, memberId, storeId, schoolId, subtotalAmount, discountAmount,
                requestMemo, null, withdrawalLimitAgreedAt, commissionRateSnapshot,
                idempotencyKey, requestHash, expiresAt);
    }

    public static Order create(String orderCode, Long memberId, Long storeId, Long schoolId,
                                int subtotalAmount, int discountAmount, String requestMemo, String fulfillmentType,
                                Instant withdrawalLimitAgreedAt, BigDecimal commissionRateSnapshot,
                                String idempotencyKey, String requestHash, Instant expiresAt) {
        if (fulfillmentType != null && !FULFILLMENT_DINE_IN.equals(fulfillmentType)
                && !FULFILLMENT_TAKEOUT.equals(fulfillmentType)) {
            throw new IllegalArgumentException("Unsupported fulfillment type");
        }
        Order order = new Order();
        order.orderCode = orderCode;
        order.memberId = memberId;
        order.storeId = storeId;
        order.schoolId = schoolId;
        order.subtotalAmount = subtotalAmount;
        order.discountAmount = discountAmount;
        order.totalAmount = LinePricing.totalOf(subtotalAmount, discountAmount);
        order.requestMemo = requestMemo;
        order.fulfillmentType = fulfillmentType;
        order.withdrawalLimitAgreedAt = withdrawalLimitAgreedAt;
        order.commissionRateSnapshot = commissionRateSnapshot;
        order.idempotencyKey = idempotencyKey;
        order.requestHash = requestHash;
        order.expiresAt = expiresAt;
        return order;
    }

    public Long getId() {
        return id;
    }

    public String getOrderCode() {
        return orderCode;
    }

    public Long getMemberId() {
        return memberId;
    }

    public Long getStoreId() {
        return storeId;
    }

    public String getStatus() {
        return status;
    }

    public LocalDate getBusinessDate() {
        return businessDate;
    }

    public Short getPickupNo() {
        return pickupNo;
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public String getRequestMemo() {
        return requestMemo;
    }

    public String getFulfillmentType() {
        return fulfillmentType == null ? fulfillmentTypeFromLegacyMemo(requestMemo) : fulfillmentType;
    }

    /** 과거 Android가 전용으로 보낸 두 태그만 읽는다. 자유 문장·부분 문자열로는 추정하지 않는다. */
    public static String fulfillmentTypeFromLegacyMemo(String memo) {
        if (memo == null) {
            return null;
        }
        return switch (memo.strip()) {
            case "[매장 섭취]" -> FULFILLMENT_DINE_IN;
            case "[테이크아웃]" -> FULFILLMENT_TAKEOUT;
            default -> null;
        };
    }

    public Instant getAcceptedAt() {
        return acceptedAt;
    }

    public Instant getMakingAt() {
        return makingAt;
    }

    public Instant getReadyAt() {
        return readyAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public Instant getExpiredAt() {
        return expiredAt;
    }

    public int getSubtotalAmount() {
        return subtotalAmount;
    }

    public int getDiscountAmount() {
        return discountAmount;
    }

    public int getTotalAmount() {
        return totalAmount;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCanceledAt() {
        return canceledAt;
    }

    public Instant getAutoCanceledAt() {
        return autoCanceledAt;
    }

    public Instant getUnclaimedAt() { return unclaimedAt; }

    public Instant getCleanupAvailableAt() {
        if (cleanupAvailableAt != null) {
            return cleanupAvailableAt;
        }
        return readyAt == null ? null : readyAt.plus(Duration.ofMinutes(PickupHoldPolicy.DEFAULT_MINUTES));
    }

    public Instant getPartiallyRefundedAt() { return partiallyRefundedAt; }

    public Instant getRefundedAt() { return refundedAt; }

    public Instant getRejectedAt() {
        return rejectedAt;
    }

    public String getRejectReasonCode() {
        return rejectReasonCode;
    }

    public String getRejectReasonDetail() {
        return rejectReasonDetail;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** 결제 확인 후 접수. 주문/결제/픽업번호/이력은 호출자의 한 트랜잭션에서 확정한다. */
    public void place(Instant now, LocalDate businessDate, short pickupNo, Instant requestDeadlineAt) {
        requireStatus(STATUS_PENDING_PAYMENT);
        if (requestDeadlineAt == null || !requestDeadlineAt.isAfter(now)) {
            throw new IllegalArgumentException("수락 대기 기한은 접수 시각보다 뒤여야 한다.");
        }
        this.status = STATUS_REQUESTED;
        this.placedAt = now;
        this.requestDeadlineAt = requestDeadlineAt;
        this.businessDate = businessDate;
        this.pickupNo = pickupNo;
    }

    /** MS-22 수락: REQUESTED → ACCEPTED. */
    public void accept(Instant now) {
        requireOpenRequest(now);
        status = STATUS_ACCEPTED;
        acceptedAt = now;
    }

    public void markForAppReview() {
        requireStatus(STATUS_PENDING_PAYMENT);
        appReview = true;
    }

    public boolean isAppReview() {
        return appReview;
    }

    public Instant getAppReviewNextAt() {
        return appReviewNextAt;
    }

    public void scheduleAppReviewStep(Instant now) {
        if (!appReview) return;
        appReviewNextAt = switch (status) {
            case STATUS_REQUESTED -> now.plusSeconds(30);
            case STATUS_ACCEPTED -> now.plusSeconds(20);
            case STATUS_MAKING -> now.plusSeconds(30);
            case STATUS_READY -> now.plusSeconds(60);
            default -> null;
        };
    }

    /** MS-19 고객 취소: 매장이 수락하기 전 REQUESTED에서만 취소한다. */
    public void cancel(Instant now) {
        requireOpenRequest(now);
        status = STATUS_CANCELED;
        canceledAt = now;
        appReviewNextAt = null;
    }

    public boolean isRequestTimeoutDue(Instant now) {
        return STATUS_REQUESTED.equals(status) && requestDeadlineAt != null
                && !requestDeadlineAt.isAfter(now);
    }

    public Instant getRequestDeadlineAt() {
        return requestDeadlineAt;
    }

    public boolean isCustomerCancelable(Instant now) {
        return STATUS_REQUESTED.equals(status) && requestDeadlineAt != null && now.isBefore(requestDeadlineAt);
    }

    private void requireOpenRequest(Instant now) {
        requireStatus(STATUS_REQUESTED);
        if (!isCustomerCancelable(now)) {
            throw new InvalidOrderTransitionException(status, requestDeadlineAt);
        }
    }

    /** 접수 때 저장한 기한까지 수락되지 않은 주문을 고객 취소와 구분한다. */
    public void autoCancelRequested(Instant now) {
        requireStatus(STATUS_REQUESTED);
        if (!isRequestTimeoutDue(now)) {
            throw new IllegalArgumentException("수락 대기 기한에 도달하지 않았다.");
        }
        status = STATUS_AUTO_CANCELED;
        autoCanceledAt = now;
    }

    public boolean isUnclaimedDue(Instant now) {
        Instant availableAt = getCleanupAvailableAt();
        return STATUS_READY.equals(status) && availableAt != null && !availableAt.isAfter(now);
    }

    /** 미수령 정리는 환불을 발생시키지 않는다. */
    public void markUnclaimed(Instant now) {
        requireStatus(STATUS_READY);
        if (!isUnclaimedDue(now)) {
            throw new IllegalArgumentException("픽업 준비 후 20분이 지나지 않았다.");
        }
        status = STATUS_UNCLAIMED;
        unclaimedAt = now;
    }

    public void recordStaffRefund(Instant now, boolean fullRefund) {
        if (!STATUS_COMPLETED.equals(status) && !STATUS_UNCLAIMED.equals(status)
                && !STATUS_PARTIALLY_REFUNDED.equals(status)) {
            throw new InvalidOrderTransitionException(status);
        }
        if (fullRefund) {
            status = STATUS_REFUNDED;
            refundedAt = now;
        } else {
            status = STATUS_PARTIALLY_REFUNDED;
            partiallyRefundedAt = now;
        }
    }

    /** MS-23 매장 거절: 접수 대기 주문을 사유와 함께 거절한다. */
    public void reject(Instant now, OrderRejectReason reason, String detail) {
        requireOpenRequest(now);
        recordRejection(now, reason, detail);
    }

    /** PG 결제가 확인됐지만 품절·마감 등으로 접수할 수 없을 때 시스템이 환불과 함께 거절한다. */
    public void rejectBeforePlacement(Instant now, OrderRejectReason reason, String detail) {
        requireStatus(STATUS_PENDING_PAYMENT);
        recordRejection(now, reason, detail);
    }

    private void recordRejection(Instant now, OrderRejectReason reason, String detail) {
        status = STATUS_REJECTED;
        rejectedAt = now;
        rejectReasonCode = reason.name();
        rejectReasonDetail = detail;
    }

    /** MS-24 제조 시작: ACCEPTED → MAKING. */
    public void startMaking(Instant now) {
        requireStatus(STATUS_ACCEPTED);
        status = STATUS_MAKING;
        makingAt = now;
    }

    /** MS-25 픽업 대기: MAKING → READY. */
    public void markReady(Instant now, Instant cleanupAvailableAt) {
        requireStatus(STATUS_MAKING);
        status = STATUS_READY;
        readyAt = now;
        this.cleanupAvailableAt = cleanupAvailableAt;
    }

    /** MS-26 픽업 완료: READY → COMPLETED. */
    public void complete(Instant now) {
        requireStatus(STATUS_READY);
        status = STATUS_COMPLETED;
        completedAt = now;
    }

    /** 결제 대기 만료 작업: PENDING_PAYMENT → EXPIRED. */
    public void expire(Instant now) {
        requireStatus(STATUS_PENDING_PAYMENT);
        status = STATUS_EXPIRED;
        expiredAt = now;
    }

    private void requireStatus(String expected) {
        if (!expected.equals(status)) {
            throw new InvalidOrderTransitionException(status);
        }
    }
}
