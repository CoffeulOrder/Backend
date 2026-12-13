package com.coffeul.payment.api;

import java.time.Instant;
import java.util.Optional;

public interface PortOnePaymentApi {
    Attempt findAttempt(Long orderId, String paymentId);

    Optional<Attempt> findAttemptByPaymentId(String paymentId);

    Attempt lockAttempt(Long orderId, String paymentId);

    Approval verify(Attempt attempt);

    void recordApproval(Attempt attempt, Approval approval);

    RetryAttempt findCurrentAttempt(Long orderId);

    RetryAttempt lockCurrentAttempt(Long orderId);

    RetryState inspectRetry(Attempt attempt);

    void requireCheckoutAvailable(Attempt attempt);

    void resumeFailedAttempt(Attempt attempt);

    record RetryAttempt(Attempt attempt, int attemptNo) { }

    enum RetryState { NOT_FOUND, READY, FAILED, PAID, WAITING, CANCELED }

    record Attempt(long id, long orderId, String paymentId, String status, int amount, String storeId, String channelKey,
                   String method, Instant approvedAt, boolean appReview) {
        public boolean approved() {
            return "APPROVED".equals(status);
        }

        public boolean awaitingConfirmation() {
            return "READY".equals(status) || "UNKNOWN".equals(status);
        }
    }

    record Approval(String transactionId, String method, Instant paidAt, ReceiptMetadata receiptMetadata) {
        public Approval {
            if (receiptMetadata == null) receiptMetadata = ReceiptMetadata.NONE;
        }

        public Approval(String transactionId, String method, Instant paidAt) {
            this(transactionId, method, paidAt, ReceiptMetadata.NONE);
        }
    }

    /** 영수증용 승인 정보. 카드번호는 BIN(앞 6~8자리)과 끝 네 자리만 담고, 전체 번호는 담지 않는다. */
    record ReceiptMetadata(String cardLastFour, Integer installmentMonths, String approvalNumber, String easyPayProvider,
                           String cardBin, String cardIssuer) {
        public static final ReceiptMetadata NONE = new ReceiptMetadata(null, null, null, null, null, null);

        public ReceiptMetadata(String cardLastFour, Integer installmentMonths, String approvalNumber, String easyPayProvider) {
            this(cardLastFour, installmentMonths, approvalNumber, easyPayProvider, null, null);
        }

        public ReceiptMetadata {
            if (cardLastFour != null && !cardLastFour.matches("[0-9]{4}")) cardLastFour = null;
            if (cardBin != null && !cardBin.matches("[0-9]{6,8}")) cardBin = null;
            if (cardIssuer != null && !cardIssuer.matches("[A-Z][A-Z0-9_]{0,39}")) cardIssuer = null;
            if (installmentMonths != null && (installmentMonths < 0 || installmentMonths > 99)) installmentMonths = null;
            if (approvalNumber != null && (!approvalNumber.matches("[A-Za-z0-9][A-Za-z0-9-]{0,63}")
                    || approvalNumber.replace("-", "").matches(".*[0-9]{12,}.*"))) {
                approvalNumber = null;
            }
            if (easyPayProvider != null && !easyPayProvider.matches("[A-Z][A-Z0-9_]{0,39}")) easyPayProvider = null;
        }
    }
}
