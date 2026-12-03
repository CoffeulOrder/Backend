package com.coffeul.store.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.store.application.StaffPasswordService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** B10 직원 비밀번호 변경 · 임시 비밀번호 초기화. 계약은 docs/STAFF_TEMPORARY_PASSWORD_API.md. */
@RestController
@RequestMapping("/api/v1/staff")
public class StaffPasswordController {

    private final StaffPasswordService passwords;

    public StaffPasswordController(StaffPasswordService passwords) {
        this.passwords = passwords;
    }

    public record ChangeRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {
    }

    public record ChangeResponse(String accessToken, String refreshToken, long expiresIn, boolean temporaryPassword) {
    }

    public record TemporaryPasswordResponse(Long staffAccountId, String loginId, String password) {
    }

    @PostMapping("/me/password")
    public ResponseEntity<ApiResponse<ChangeResponse>> change(AuthUser staff, @RequestBody @Valid ChangeRequest request) {
        var tokens = passwords.change(staff, request.currentPassword(), request.newPassword());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("비밀번호를 바꿨어요.",
                        new ChangeResponse(tokens.accessToken(), tokens.refreshToken(), tokens.expiresIn(), false)));
    }

    @PostMapping("/accounts/{staffAccountId}/temporary-password")
    public ResponseEntity<ApiResponse<TemporaryPasswordResponse>> reset(AuthUser owner, @PathVariable Long staffAccountId) {
        var issued = passwords.resetToTemporary(owner, staffAccountId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("임시 비밀번호로 초기화했어요. 이 화면을 벗어나면 다시 볼 수 없어요.",
                        new TemporaryPasswordResponse(issued.staffAccountId(), issued.loginId(), issued.password())));
    }
}
