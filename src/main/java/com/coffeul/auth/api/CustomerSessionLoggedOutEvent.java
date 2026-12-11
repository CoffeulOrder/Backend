package com.coffeul.auth.api;

/** 확정된 고객의 로그인 계열을 로그아웃 트랜잭션에서 해제한다. */
public record CustomerSessionLoggedOutEvent(long memberId, String familyId) {
}
