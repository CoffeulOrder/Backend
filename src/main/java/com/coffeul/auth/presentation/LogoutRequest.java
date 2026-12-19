package com.coffeul.auth.presentation;

/** MS-4 요청 본문. 기존 호환을 위해 pushToken을 받으며 기기 해제는 로그인 계열을 기준으로 한다. */
public record LogoutRequest(String refreshToken, String pushToken) {
}
