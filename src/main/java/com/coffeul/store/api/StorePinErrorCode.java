package com.coffeul.store.api;

import com.coffeul.common.error.ErrorCode;

public enum StorePinErrorCode implements ErrorCode {
    INVALID_PROOF(403, "PIN001", "매장 2차 비밀번호를 확인해주세요."),
    VERIFICATION_UNAVAILABLE(503, "PIN002", "매장 2차 비밀번호 확인을 사용할 수 없어요.");

    private final int status;
    private final String code;
    private final String message;

    StorePinErrorCode(int status, String code, String message) {
        this.status = status;
        this.code = code;
        this.message = message;
    }

    @Override public int status() { return status; }
    @Override public String code() { return code; }
    @Override public String message() { return message; }
}
