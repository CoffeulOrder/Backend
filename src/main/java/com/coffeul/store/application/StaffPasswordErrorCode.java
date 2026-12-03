package com.coffeul.store.application;

import com.coffeul.common.error.ErrorCode;

/** 직원 비밀번호 변경 · 초기화(B10) 오류. 401을 쓰지 않는다 — 앱이 세션 만료로 오해해 토큰 재발급을 돌리지 않게 한다. */
public enum StaffPasswordErrorCode implements ErrorCode {
    CURRENT_PASSWORD_MISMATCH(400, "STF001", "현재 비밀번호가 올바르지 않아요."),
    POLICY_VIOLATION(400, "STF002", "비밀번호는 8자 이상 72바이트 이하이고, 영문과 숫자를 포함해야 해요."),
    SAME_AS_CURRENT(400, "STF003", "지금 쓰는 비밀번호와 다른 비밀번호로 바꿔주세요."),
    ACCOUNT_NOT_FOUND(404, "STF004", "직원 계정을 찾을 수 없어요."),
    CHANGE_THROTTLED(423, "STF005", "비밀번호를 여러 번 틀렸어요. 잠시 뒤 다시 시도해주세요.");

    private final int status;
    private final String code;
    private final String message;

    StaffPasswordErrorCode(int status, String code, String message) {
        this.status = status;
        this.code = code;
        this.message = message;
    }

    @Override public int status() { return status; }
    @Override public String code() { return code; }
    @Override public String message() { return message; }
}
