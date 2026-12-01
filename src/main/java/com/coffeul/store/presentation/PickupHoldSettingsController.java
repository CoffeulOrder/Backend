package com.coffeul.store.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.store.application.PickupHoldSettingsService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalTime;
import java.util.List;

@RestController
@RequestMapping("/api/v1/staff/stores/{storeId}/pickup-hold-settings")
public class PickupHoldSettingsController {

    private final PickupHoldSettingsService settings;

    public PickupHoldSettingsController(PickupHoldSettingsService settings) {
        this.settings = settings;
    }

    public record DayRequest(@NotNull Integer dayOfWeek, LocalTime openTime, LocalTime closeTime,
                             LocalTime lastOrderTime, @NotNull Boolean closed) {
        PickupHoldSettingsService.Day toDay() {
            return new PickupHoldSettingsService.Day(dayOfWeek, openTime, closeTime, lastOrderTime, closed);
        }
    }

    public record UpdateRequest(@NotNull Integer holdMinutes,
                                @NotNull @Size(min = 7, max = 7) List<@NotNull @Valid DayRequest> days) {
    }

    @GetMapping
    public ApiResponse<PickupHoldSettingsService.Settings> get(AuthUser staff, @PathVariable Long storeId) {
        return ApiResponse.success("픽업 보관 설정을 불러왔어요.", settings.get(staff, storeId));
    }

    @PatchMapping
    public ApiResponse<PickupHoldSettingsService.Settings> update(AuthUser staff, @PathVariable Long storeId,
                                                                 @RequestBody @Valid UpdateRequest request) {
        var days = request.days().stream().map(DayRequest::toDay).toList();
        return ApiResponse.success("픽업 보관 설정을 저장했어요.", settings.update(staff, storeId, request.holdMinutes(), days));
    }
}
