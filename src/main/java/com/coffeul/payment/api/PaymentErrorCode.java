package com.coffeul.payment.api;

import com.coffeul.common.error.ErrorCode;

public enum PaymentErrorCode implements ErrorCode {
    AMOUNT_MISMATCH(400, "PY001", "결제 금액이 주문 금액과 달라요."),
    ATTEMPT_NOT_FOUND(404, "PY005", "결제 정보를 찾을 수 없어요."),
    SETUP_NOT_READY(503, "PY006", "매장 결제 설정이 준비되지 않았어요."),
    INVALID_STATE(409, "PY008", "지금 결제를 확정할 수 없어요."),
    NOT_PAID(409, "PY009", "결제 완료가 아직 확인되지 않았어요."),
    LOOKUP_UNAVAILABLE(503, "PY010", "결제 상태를 확인할 수 없어요. 잠시 후 다시 확인해주세요."),
    PAYMENT_CONTEXT_MISMATCH(409, "PY011", "주문의 결제 정보가 일치하지 않아요."),
    RESULT_PENDING(409, "PY012", "이전 결제 결과를 확인하고 있어요. 잠시 후 주문 내역을 확인해주세요."),
    ORDER_NOT_ACCEPTED(409, "PY013", "주문을 접수하지 못했어요. 환불 상태를 확인해 주세요."),
    ORDER_EXPIRED(409, "OD009", "결제 시간이 지나 주문이 만료됐어요."),
    REFUND_AMOUNT_EXCEEDED(400, "PY014", "환불 가능한 금액을 초과했어요."),
    REFUND_WINDOW_EXPIRED(409, "PY015", "환불 가능한 시간이 지났어요."),
    REFUND_IN_PROGRESS(409, "PY016", "진행 중인 환불이 있어요. 처리 결과를 확인해주세요."),
    REFUND_NEEDS_REVIEW(409, "PY017", "확인이 필요한 환불이 있어요. 처리 결과를 확인해주세요."),
    REFUND_IDEMPOTENCY_CONFLICT(409, "PY018", "같은 요청 키로 다른 환불을 보낼 수 없어요."),
    REFUND_POLICY_NOT_READY(503, "PY019", "환불 정책이 준비되지 않았어요."),
    REFUND_READY_TIME_UNAVAILABLE(409, "PY020", "준비 완료 시각을 확인할 수 없어 환불을 진행할 수 없어요.");

    private final int status;
    private final String code;
    private final String message;

    PaymentErrorCode(int status, String code, String message) {
        this.status = status;
        this.code = code;
        this.message = message;
    }
    public int status() { return status; }
    public String code() { return code; }
    public String message() { return message; }
}
