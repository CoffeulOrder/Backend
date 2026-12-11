package com.coffeul.payment.api;

import java.time.Instant;
import java.util.Optional;

/** PG 자격증명·거래 키·오류 원문을 포함하지 않는 결제 상태 조회. */
public interface PaymentStatusApi {
    Optional<Snapshot> findLatest(long orderId);

    Optional<ReceiptApproval> findApprovedForReceipt(long orderId);

    record ReceiptApproval(int amount, String method, String easyPayProvider, String maskedCardNumber,
                           Integer installmentMonths, String approvalNumber, Instant approvedAt) { }

    record Snapshot(int attemptNo, String pgProvider, String pgOrderId, String status, int amount,
                    String method, Instant approvedAt, Instant canceledAt, Refund refund) { }
    record Refund(String status, int amount, Instant succeededAt, int refundedAmount, int pendingAmount,
                  int remainingAmount, boolean hasFailedRefund, String reason, String customerMemo) {
        public Refund(String status, int amount, Instant succeededAt) {
            this(status, amount, succeededAt, "SUCCEEDED".equals(status) ? amount : 0,
                    "REQUESTED".equals(status) ? amount : 0, 0, "FAILED".equals(status), null, null);
        }
    }
}
