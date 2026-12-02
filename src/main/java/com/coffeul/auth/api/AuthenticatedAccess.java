package com.coffeul.auth.api;

import java.time.Instant;

/** 연결을 유지하는 API에서 사용하는 검증된 인증 주체와 액세스 토큰의 만료 시각. */
public record AuthenticatedAccess(AuthUser user, Instant expiresAt) {
}
