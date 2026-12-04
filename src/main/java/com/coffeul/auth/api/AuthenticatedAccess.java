package com.coffeul.auth.api;

import java.time.Instant;

/** 검증된 인증 주체와 액세스 토큰 만료 시각, 발급 시 연결된 로그인 계열. */
public record AuthenticatedAccess(AuthUser user, Instant expiresAt, String sessionFamilyId) {
    public AuthenticatedAccess(AuthUser user, Instant expiresAt) {
        this(user, expiresAt, null);
    }
}
