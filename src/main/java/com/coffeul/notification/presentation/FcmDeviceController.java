package com.coffeul.notification.presentation;

import com.coffeul.auth.api.AuthenticatedAccess;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.notification.application.FcmDeviceRegistration;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class FcmDeviceController {
    private final FcmDeviceRegistration registration;

    public FcmDeviceController(FcmDeviceRegistration registration) {
        this.registration = registration;
    }

    @PutMapping("/api/v1/devices/push-token")
    public ApiResponse<Void> register(@Parameter(hidden = true) AuthenticatedAccess access,
                                     @Valid @RequestBody RegistrationRequest request) {
        registration.register(access, request.pushToken());
        return ApiResponse.success("알림 기기를 등록했어요.");
    }

    public record RegistrationRequest(
            @NotNull @Pattern(regexp = FcmDeviceRegistration.TOKEN_PATTERN) String pushToken,
            @NotNull @Pattern(regexp = "FCM") String tokenType,
            @NotNull @Pattern(regexp = "ANDROID") String platform,
            @NotNull @Pattern(regexp = "CUSTOMER") String appType) {
    }
}
