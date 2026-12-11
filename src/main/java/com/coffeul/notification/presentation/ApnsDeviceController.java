package com.coffeul.notification.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.member.api.MemberStatusApi;
import com.coffeul.notification.infrastructure.ApnsNotificationRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ApnsDeviceController {
    private static final String PATH = "/api/v1/devices/apns-token";
    private final ApnsNotificationRepository tokens;
    private final MemberStatusApi members;

    public ApnsDeviceController(ApnsNotificationRepository tokens, MemberStatusApi members) {
        this.tokens = tokens;
        this.members = members;
    }

    @PutMapping(PATH)
    public ApiResponse<Void> register(AuthUser user, @Valid @RequestBody DeviceToken request) {
        if (!members.isActive(customerId(user))) throw new BusinessException(CommonErrorCode.FORBIDDEN);
        tokens.register(user.id(), request.token(), request.environment());
        return ApiResponse.success("알림 기기를 등록했어요.");
    }

    @DeleteMapping(PATH)
    public ApiResponse<Void> unregister(AuthUser user, @Valid @RequestBody DeviceToken request) {
        tokens.unregister(customerId(user), request.token(), request.environment());
        return ApiResponse.success("알림 기기 등록을 해제했어요.");
    }

    private long customerId(AuthUser user) {
        if (user.type() != AuthUser.SubjectType.MEMBER || user.role() != AuthUser.Role.CUSTOMER) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        return user.id();
    }

    public record DeviceToken(
            @NotBlank @Pattern(regexp = "(?:[0-9a-f]{2}){16,100}") String token,
            @NotBlank @Pattern(regexp = "SANDBOX|PRODUCTION") String environment) {
    }
}
