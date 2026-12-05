package com.coffeul.payment.api;

public record PaymentAttemptView(int attemptNo, String pgProvider, String pgOrderId, String clientKey,
                                 PortOneCheckout portOne) {
    /** 심사용 주문의 로컬 즉시 승인을 나타내는 표시값. 이 값이면 체크아웃을 열지 않는다. */
    public static final String APP_REVIEW_PROVIDER = "APP_REVIEW";

    public PaymentAttemptView(int attemptNo, String pgProvider, String pgOrderId, String clientKey) {
        this(attemptNo, pgProvider, pgOrderId, clientKey, null);
    }

    public record PortOneCheckout(String storeId, String channelKey, String paymentId, String currency) { }
}
