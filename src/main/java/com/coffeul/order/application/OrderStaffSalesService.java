package com.coffeul.order.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.payment.api.StoreSalesReadApi;
import com.coffeul.payment.api.StoreSalesReadApi.HourlySales;
import com.coffeul.payment.api.StoreSalesReadApi.MenuSales;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StoreQueryApi;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.stream.Collectors;

/** 사장님 앱용 내부 매출 조회. 공개 경로에는 매장 PIN 확인을 연결한다. */
@Service
public class OrderStaffSalesService {
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);

    private final OrderStaffReadAccess access;
    private final StoreQueryApi stores;
    private final StoreSalesReadApi payments;

    public OrderStaffSalesService(OrderStaffReadAccess access, StoreQueryApi stores, StoreSalesReadApi payments) {
        this.access = access;
        this.stores = stores;
        this.payments = payments;
    }

    public enum Period { DAY, WEEK, MONTH }

    public record Totals(long grossAmount, long refundedAmount, long netAmount, long orderCount,
                         long refundedOrderCount, long refundTransactionCount) {
        private static Totals from(List<HourlySales> hours) {
            long gross = 0;
            long refunds = 0;
            long orders = 0;
            long refundedOrders = 0;
            long refundTransactions = 0;
            for (HourlySales hour : hours) {
                gross += hour.grossAmount();
                refunds += hour.refundedAmount();
                orders += hour.orderCount();
                refundedOrders += hour.refundedOrderCount();
                refundTransactions += hour.refundTransactionCount();
            }
            return new Totals(gross, refunds, gross - refunds, orders, refundedOrders, refundTransactions);
        }
    }

    public record Day(LocalDate date, Totals totals, List<HourlySales> hours) { }

    public record Report(LocalDate firstAvailableDate, LocalDate fromInclusive, LocalDate toExclusive,
                         Totals totals, List<Day> days, List<MenuSales> topMenus) { }

    @Transactional(readOnly = true)
    public Report read(AuthUser staff, Long storeId, Period period, LocalDate date) {
        access.requireActiveStaff(staff);
        var store = stores.findById(storeId).orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
        access.checkStore(staff, storeId);
        var firstAvailableDate = monday(LocalDate.ofInstant(store.createdAt(), KST));
        var start = switch (period) {
            case DAY -> date;
            case WEEK -> monday(date);
            case MONTH -> date.withDayOfMonth(1);
        };
        var end = switch (period) {
            case DAY -> start.plusDays(1);
            case WEEK -> start.plusWeeks(1);
            case MONTH -> start.plusMonths(1);
        };
        if (!firstAvailableDate.isBefore(end)) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, "매출을 조회할 수 없는 기간이에요.");
        }
        var from = start.isBefore(firstAvailableDate) ? firstAvailableDate : start;
        var data = payments.readByApprovalDate(storeId, from, end, KST);
        var hoursByDay = data.hours().stream().collect(Collectors.groupingBy(HourlySales::date));
        var days = from.datesUntil(end).map(day -> {
            var hours = hoursByDay.getOrDefault(day, List.of());
            return new Day(day, Totals.from(hours), hours);
        }).toList();
        return new Report(firstAvailableDate, from, end, Totals.from(data.hours()), days, data.topMenus());
    }

    private LocalDate monday(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}
