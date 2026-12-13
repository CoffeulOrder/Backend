package com.coffeul.order.domain;

/**
 * 주문 항목 금액 계산 — DB · Spring 없이 단독으로 도는 순수 함수 (rules.py TEST_STRATEGY: 단위 테스트).
 * 금액 컬럼(orders · order_line · payment)이 모두 INT라서 계산이 int 범위를 넘으면 조용히 감기지 않고
 * {@link OrderAmountOverflowException}으로 거절한다. 감긴 금액으로 결제가 열리면 안 된다.
 */
public final class LinePricing {

    private LinePricing() {
    }

    public static int unitPrice(int basePrice, int optionPriceDeltaSum) {
        try {
            return Math.addExact(basePrice, optionPriceDeltaSum);
        } catch (ArithmeticException e) {
            throw new OrderAmountOverflowException(
                    "단가가 int 범위를 넘음: 기본가 " + basePrice + " + 옵션 추가금 " + optionPriceDeltaSum, e);
        }
    }

    public static int lineAmount(int unitPrice, int quantity) {
        try {
            return Math.multiplyExact(unitPrice, quantity);
        } catch (ArithmeticException e) {
            throw new OrderAmountOverflowException(
                    "줄 금액이 int 범위를 넘음: 단가 " + unitPrice + " × 수량 " + quantity, e);
        }
    }

    public static int addToSubtotal(int subtotalSoFar, int lineAmount) {
        try {
            return Math.addExact(subtotalSoFar, lineAmount);
        } catch (ArithmeticException e) {
            throw new OrderAmountOverflowException(
                    "주문 합계가 int 범위를 넘음: 누적 " + subtotalSoFar + " + 줄 금액 " + lineAmount, e);
        }
    }

    public static int totalOf(int subtotalAmount, int discountAmount) {
        try {
            return Math.subtractExact(subtotalAmount, discountAmount);
        } catch (ArithmeticException e) {
            throw new OrderAmountOverflowException(
                    "결제 금액이 int 범위를 넘음: 합계 " + subtotalAmount + " − 할인 " + discountAmount, e);
        }
    }
}
