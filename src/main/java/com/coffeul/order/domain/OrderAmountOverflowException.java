package com.coffeul.order.domain;

/** 주문 금액 계산(단가·줄 금액·합계)이 int 범위를 넘을 때. 순수 도메인 예외 — HTTP 매핑은 application 계층이 한다. */
public class OrderAmountOverflowException extends RuntimeException {

    public OrderAmountOverflowException(String message, ArithmeticException cause) {
        super(message, cause);
    }
}
