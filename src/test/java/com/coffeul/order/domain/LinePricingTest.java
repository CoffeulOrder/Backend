package com.coffeul.order.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LinePricingTest {

    @Test
    void unitPriceAddsOptionDeltas() {
        // 아메리카노 ICE·L: 기본가 1500 + 사이즈 500 = 2000 (설계안 공식 CSV 값)
        assertEquals(2000, LinePricing.unitPrice(1500, 500));
    }

    @Test
    void lineAmountMultipliesByQuantity() {
        assertEquals(4000, LinePricing.lineAmount(2000, 2));
    }

    @Test
    void totalIsSubtotalMinusDiscount() {
        assertEquals(6500, LinePricing.totalOf(6500, 0));
        assertEquals(5000, LinePricing.totalOf(6500, 1500));
    }

    @Test
    void addToSubtotalAddsLineAmount() {
        assertEquals(10000, LinePricing.addToSubtotal(4000, 6000));
    }

    @Test
    void unitPriceAcceptsExactlyIntMax() {
        assertEquals(Integer.MAX_VALUE, LinePricing.unitPrice(Integer.MAX_VALUE - 500, 500));
    }

    @Test
    void unitPriceOverIntMaxThrows() {
        // 2,000,000,000 + 500,000,000 = 2,500,000,000 → int로 감기면 음수가 된다
        assertThrows(OrderAmountOverflowException.class, () -> LinePricing.unitPrice(2_000_000_000, 500_000_000));
        assertThrows(OrderAmountOverflowException.class, () -> LinePricing.unitPrice(Integer.MAX_VALUE, 1));
    }

    @Test
    void lineAmountAcceptsExactlyIntMax() {
        assertEquals(Integer.MAX_VALUE, LinePricing.lineAmount(Integer.MAX_VALUE, 1));
        assertEquals(2_147_483_646, LinePricing.lineAmount(1_073_741_823, 2));
    }

    @Test
    void lineAmountOverIntMaxThrows() {
        // 1,073,741,824 × 2 = Integer.MAX_VALUE + 1
        assertThrows(OrderAmountOverflowException.class, () -> LinePricing.lineAmount(1_073_741_824, 2));
        // 줄마다 20개 × 110,000,000원 = 2,200,000,000
        assertThrows(OrderAmountOverflowException.class, () -> LinePricing.lineAmount(110_000_000, 20));
    }

    @Test
    void addToSubtotalAcceptsExactlyIntMax() {
        assertEquals(Integer.MAX_VALUE, LinePricing.addToSubtotal(Integer.MAX_VALUE - 1, 1));
    }

    @Test
    void addToSubtotalOverIntMaxThrows() {
        assertThrows(OrderAmountOverflowException.class, () -> LinePricing.addToSubtotal(Integer.MAX_VALUE, 1));
    }

    @Test
    void twentyMaxedLinesOverflowSubtotal() {
        // 줄마다 219,999,780원(int 안)이지만 20줄 합계 4,399,995,600원은 int 밖 — 9줄(1,979,998,020원)까지는 담기고 10번째 줄에서 막혀야 한다
        int lineAmount = LinePricing.lineAmount(LinePricing.unitPrice(999_999, 10 * 999_999), 20);
        assertEquals(219_999_780, lineAmount);

        int subtotal = 0;
        for (int line = 1; line <= 9; line++) {
            subtotal = LinePricing.addToSubtotal(subtotal, lineAmount);
        }
        assertEquals(1_979_998_020, subtotal);

        int subtotalAfterNineLines = subtotal;
        assertThrows(OrderAmountOverflowException.class,
                () -> LinePricing.addToSubtotal(subtotalAfterNineLines, lineAmount));
    }

    @Test
    void totalOfUnderflowThrows() {
        assertThrows(OrderAmountOverflowException.class, () -> LinePricing.totalOf(Integer.MIN_VALUE, 1));
    }
}
