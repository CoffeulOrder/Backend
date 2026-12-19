package com.coffeul.auth.api;

public interface CustomerSessionApi {
    /** 현재 트랜잭션에서 고객의 로그인 계열이 유효한지 확인한다. */
    boolean isActive(long memberId, String familyId);
}
