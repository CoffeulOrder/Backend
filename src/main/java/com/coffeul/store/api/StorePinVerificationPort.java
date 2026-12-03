package com.coffeul.store.api;

import com.coffeul.auth.api.AuthUser;

/** 매장 PIN 확인 뒤 발급된 증명을 현재 계정·매장·기능 범위에서 검증한다. */
public interface StorePinVerificationPort {
    enum Scope { SALES, MENU_WRITE }

    /** 누락·불일치·만료·초기화로 폐기된 증명은 PIN001로 거절한다. */
    void requireProof(AuthUser actor, Long storeId, Scope scope, String proof);
}
