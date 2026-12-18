package com.coffeul.payment.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.payment.api.PaymentCancellationApi.RefundSummary;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.api.StaffRefundApi;
import com.coffeul.payment.infrastructure.PaymentCancellationRepository;
import com.coffeul.payment.infrastructure.PaymentCancellationRepository.Payment;
import com.coffeul.payment.infrastructure.PaymentCancellationRepository.StaffRequest;
import com.coffeul.payment.infrastructure.StaffRefundPolicyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

@Service
public class StaffRefundService implements StaffRefundApi {
    private final PaymentCancellationRepository refunds;
    private final StaffRefundPolicyRepository policy;
    private final PaymentCancellationGateway gateway;

    public StaffRefundService(PaymentCancellationRepository refunds, StaffRefundPolicyRepository policy,
                               PaymentCancellationGateway gateway) {
        this.refunds = refunds;
        this.policy = policy;
        this.gateway = gateway;
    }

    @Override
    @Transactional(readOnly = true)
    public Summary inspect(Long orderId, Instant readyAt, Instant now) {
        Payment payment = refunds.findPayment(orderId)
                .orElseThrow(() -> new BusinessException(PaymentErrorCode.ATTEMPT_NOT_FOUND));
        return summarize(payment, readyAt, now);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasRequest(Long orderId, String clientIdempotencyKey) {
        return refunds.findPayment(orderId)
                .flatMap(payment -> refunds.findStaffRequest(payment.id(), clientIdempotencyKey)).isPresent();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasRemainingRefundRequest(Long orderId, String clientIdempotencyKey) {
        return hasRequest(orderId, remainingRefundKey(clientIdempotencyKey));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Submission request(Long orderId, Long staffId, int amount, String reason, String customerMemo,
                              String clientIdempotencyKey, Instant readyAt, Instant now) {
        if (amount <= 0) throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        validateText(reason, customerMemo);
        validateKey(clientIdempotencyKey);
        return requestRefund(orderId, staffId, amount, reason, customerMemo, clientIdempotencyKey, readyAt, now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Submission refundRemaining(Long orderId, Long staffId, String reason, String customerMemo,
                                      String clientIdempotencyKey, Instant readyAt, Instant now) {
        validateText(reason, customerMemo);
        return requestRefund(orderId, staffId, null, reason, customerMemo, remainingRefundKey(clientIdempotencyKey),
                readyAt, now);
    }

    private Submission requestRefund(Long orderId, Long staffId, Integer requestedAmount, String reason, String customerMemo,
                                     String refundKey, Instant readyAt, Instant now) {
        String normalizedReason = reason.strip();
        String memo = customerMemo == null || customerMemo.isBlank() ? null : customerMemo.strip();
        Payment payment = refunds.lockPayment(orderId)
                .orElseThrow(() -> new BusinessException(PaymentErrorCode.ATTEMPT_NOT_FOUND));
        var existing = refunds.findStaffRequest(payment.id(), refundKey);
        if (existing.isPresent()) {
            StaffRequest request = existing.get();
            if ((requestedAmount != null && request.cancellation().amount() != requestedAmount)
                    || !Objects.equals(request.staffId(), staffId)
                    || !Objects.equals(request.reason(), normalizedReason) || !Objects.equals(request.customerMemo(), memo)) {
                throw new BusinessException(PaymentErrorCode.REFUND_IDEMPOTENCY_CONFLICT);
            }
            return submission(request);
        }
        Summary summary = summarize(payment, readyAt, now);
        if (summary.hasFailedRefund()) throw new BusinessException(PaymentErrorCode.REFUND_NEEDS_REVIEW);
        if (summary.pendingAmount() > 0) throw new BusinessException(PaymentErrorCode.REFUND_IN_PROGRESS);
        if (readyAt == null || readyAt.isAfter(now)) {
            throw new BusinessException(PaymentErrorCode.REFUND_READY_TIME_UNAVAILABLE);
        }
        if (!summary.withinWindow()) throw new BusinessException(PaymentErrorCode.REFUND_WINDOW_EXPIRED);
        int amount = requestedAmount == null ? summary.remainingAmount() : requestedAmount;
        if (amount <= 0 || amount > summary.remainingAmount()) {
            throw new BusinessException(PaymentErrorCode.REFUND_AMOUNT_EXCEEDED);
        }
        if (!"APPROVED".equals(payment.status())) throw new BusinessException(PaymentErrorCode.INVALID_STATE);
        if (!gateway.supports(payment.provider())) throw new BusinessException(PaymentErrorCode.SETUP_NOT_READY);
        return submission(refunds.insertStaffRefund(payment, staffId, amount, normalizedReason, memo,
                refundKey, summary.policyHours(), summary.totalAmount() - summary.refundedAmount()));
    }

    private Summary summarize(Payment payment, Instant readyAt, Instant now) {
        int hours = policy.windowHours();
        Instant approvedAt = refunds.approvedAt(payment.id());
        if (approvedAt == null) throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        // 준비 완료 시각은 주문 모듈에서 조회하며, POST에서는 주문 잠금 아래 전달된다.
        // 과거 주문의 누락 시각을 결제 승인·픽업 완료 시각으로 추정하지 않는다.
        Instant deadline = readyAt == null || readyAt.isAfter(now)
                ? null : readyAt.plus(Duration.ofHours(hours));
        RefundSummary refund = refunds.findSummary(payment.orderId()).orElse(null);
        int succeeded = refund == null ? 0 : refund.refundedAmount();
        int pending = refund == null ? 0 : refund.pendingAmount();
        return new Summary(approvedAt, readyAt, hours, deadline, payment.amount(), succeeded, pending,
                payment.amount() - succeeded - pending, deadline != null && !now.isAfter(deadline),
                refund != null && refund.hasFailedRefund(), refund == null ? null : refund.status());
    }

    private Submission submission(StaffRequest request) {
        return new Submission(request.cancellation().cancellationId(), request.cancellation().status(),
                request.cancellation().amount(), request.reason(), request.customerMemo());
    }

    private void validateText(String reason, String memo) {
        if (reason == null || reason.isBlank() || reason.length() > 200 || (memo != null && memo.length() > 200)) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
    }

    private void validateKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
    }

    private String remainingRefundKey(String key) {
        validateKey(key);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
            // 일반 직원 환불의 요청 키에는 마침표를 허용하지 않는다.
            return "." + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", ex);
        }
    }
}
