package com.coffeul.order.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.order.application.OrderUnclaimedService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@RestController
public class OrderUnclaimedController {

    private final OrderUnclaimedService service;

    public OrderUnclaimedController(OrderUnclaimedService service) {
        this.service = service;
    }

    public record Response(Long orderId, String status, OffsetDateTime unclaimedAt) {
    }

    @PostMapping("/api/v1/staff/orders/{orderId}/cleanup")
    public ApiResponse<Response> cleanup(AuthUser staff, @PathVariable Long orderId) {
        var order = service.cleanup(staff, orderId);
        return ApiResponse.success("미수령 주문을 정리했어요.", new Response(order.getId(), order.getStatus(),
                OffsetDateTime.ofInstant(order.getUnclaimedAt(), ZoneOffset.ofHours(9))));
    }
}
