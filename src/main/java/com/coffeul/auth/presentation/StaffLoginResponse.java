package com.coffeul.auth.presentation;

import java.util.List;

/** MS-2 응답. */
public record StaffLoginResponse(String accessToken, String refreshToken, long expiresIn,
                                  StaffSummary staff, List<StoreSummary> stores) {

    /** temporaryPassword가 true면 앱은 비밀번호 변경 화면부터 보여준다 (B10). */
    public record StaffSummary(Long staffId, String name, String role, boolean temporaryPassword) {
    }

    public record StoreSummary(Long storeId, String name, String status) {
    }
}
