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

import java.time.Duration;
import java.time.Instant;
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
    public Summary inspect(Long orderId, Instant now) {
        Payment payment = refunds.findPayment(orderId)
                .orElseThrow(() -> new BusinessException(PaymentErrorCode.ATTEMPT_NOT_FOUND));
        return summarize(payment, now);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasRequest(Long orderId, String clientIdempotencyKey) {
        return refunds.findPayment(orderId)
                .flatMap(payment -> refunds.findStaffRequest(payment.id(), clientIdempotencyKey)).isPresent();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Submission request(Long orderId, Long staffId, int amount, String reason, String customerMemo,
                              String clientIdempotencyKey, Instant now) {
        validate(amount, reason, customerMemo, clientIdempotencyKey);
        String normalizedReason = reason.strip();
        String memo = customerMemo == null || customerMemo.isBlank() ? null : customerMemo.strip();
        Payment payment = refunds.lockPayment(orderId)
                .orElseThrow(() -> new BusinessException(PaymentErrorCode.ATTEMPT_NOT_FOUND));
        var existing = refunds.findStaffRequest(payment.id(), clientIdempotencyKey);
        if (existing.isPresent()) {
            StaffRequest request = existing.get();
            if (request.cancellation().amount() != amount || !Objects.equals(request.staffId(), staffId)
                    || !Objects.equals(request.reason(), normalizedReason) || !Objects.equals(request.customerMemo(), memo)) {
                throw new BusinessException(PaymentErrorCode.REFUND_IDEMPOTENCY_CONFLICT);
            }
            return submission(request);
        }
        Summary summary = summarize(payment, now);
        if (summary.hasFailedRefund()) throw new BusinessException(PaymentErrorCode.REFUND_NEEDS_REVIEW);
        if (summary.pendingAmount() > 0) throw new BusinessException(PaymentErrorCode.REFUND_IN_PROGRESS);
        if (!summary.withinWindow()) throw new BusinessException(PaymentErrorCode.REFUND_WINDOW_EXPIRED);
        if (amount > summary.remainingAmount()) throw new BusinessException(PaymentErrorCode.REFUND_AMOUNT_EXCEEDED);
        if (!"APPROVED".equals(payment.status())) throw new BusinessException(PaymentErrorCode.INVALID_STATE);
        if (!gateway.supports(payment.provider())) throw new BusinessException(PaymentErrorCode.SETUP_NOT_READY);
        return submission(refunds.insertStaffRefund(payment, staffId, amount, normalizedReason, memo,
                clientIdempotencyKey, summary.policyHours(), summary.totalAmount() - summary.refundedAmount()));
    }

    private Summary summarize(Payment payment, Instant now) {
        int hours = policy.windowHours();
        Instant approvedAt = refunds.approvedAt(payment.id());
        if (approvedAt == null) throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        Instant deadline = approvedAt.plus(Duration.ofHours(hours));
        RefundSummary refund = refunds.findSummary(payment.orderId()).orElse(null);
        int succeeded = refund == null ? 0 : refund.refundedAmount();
        int pending = refund == null ? 0 : refund.pendingAmount();
        return new Summary(approvedAt, hours, deadline, payment.amount(), succeeded, pending,
                payment.amount() - succeeded - pending, !now.isAfter(deadline),
                refund != null && refund.hasFailedRefund(), refund == null ? null : refund.status());
    }

    private Submission submission(StaffRequest request) {
        return new Submission(request.cancellation().cancellationId(), request.cancellation().status(),
                request.cancellation().amount(), request.reason(), request.customerMemo());
    }

    private void validate(int amount, String reason, String memo, String key) {
        if (amount <= 0 || reason == null || reason.isBlank() || reason.length() > 200
                || (memo != null && memo.length() > 200) || key == null || !key.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED);
        }
    }
}
