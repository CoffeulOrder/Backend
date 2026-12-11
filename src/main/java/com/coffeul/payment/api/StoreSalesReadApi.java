package com.coffeul.payment.api;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/** 접수된 주문의 결제 승인 시점에 승인액과 누적 성공 환불액을 귀속한다. */
public interface StoreSalesReadApi {
    record HourlySales(LocalDate date, int hour, long grossAmount, long orderCount, long refundedAmount,
                       long refundedOrderCount, long refundTransactionCount) { }

    record MenuSales(long menuId, String name, long quantity, long lineAmount) { }

    record SalesData(List<HourlySales> hours, List<MenuSales> topMenus) { }

    SalesData readByApprovalDate(long storeId, LocalDate fromInclusive, LocalDate toExclusive, ZoneOffset offset);
}
