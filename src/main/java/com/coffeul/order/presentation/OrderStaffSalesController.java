package com.coffeul.order.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.order.application.OrderStaffSalesService;
import com.coffeul.order.application.OrderStaffSalesService.Period;
import com.coffeul.order.application.OrderStaffSalesService.Report;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
public class OrderStaffSalesController {
    private final OrderStaffSalesService sales;

    public OrderStaffSalesController(OrderStaffSalesService sales) {
        this.sales = sales;
    }

    @Operation(summary = "매장 매출 조회", description = "직원 Bearer 인증과 매출용 매장 PIN 증명이 필요합니다.")
    @GetMapping("/api/v1/staff/stores/{storeId}/sales")
    public ResponseEntity<ApiResponse<Report>> read(
            @Parameter(hidden = true) AuthUser staff,
            @PathVariable Long storeId,
            @Parameter(required = true) @RequestParam(required = false) Period period,
            @Parameter(required = true) @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Parameter(required = true) @RequestHeader(value = "X-Store-Pin-Proof", required = false) String proof) {
        var report = sales.read(staff, storeId, period, date, proof);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("매출을 불러왔어요.", report));
    }
}
