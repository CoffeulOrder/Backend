package com.coffeul.store.application;

import com.coffeul.common.error.ErrorCode;

/** 매장 PIN 설정·확인 API가 돌려주는 오류. 증명 검증 쪽 오류(PIN001·PIN002)는 store.api.StorePinErrorCode에 있다. */
public enum StorePinAccessErrorCode implements ErrorCode {
    WRONG_PIN(403, "PIN003", "매장 2차 비밀번호가 올바르지 않아요."),
    NOT_CONFIGURED(409, "PIN004", "매장 2차 비밀번호가 아직 설정되지 않았어요. 사장님 계정으로 먼저 설정해주세요.");

    private final int status;
    private final String code;
    private final String message;

    StorePinAccessErrorCode(int status, String code, String message) {
        this.status = status;
        this.code = code;
        this.message = message;
    }

    @Override public int status() { return status; }
    @Override public String code() { return code; }
    @Override public String message() { return message; }
}
