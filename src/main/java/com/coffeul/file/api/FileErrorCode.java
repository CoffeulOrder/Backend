package com.coffeul.file.api;

import com.coffeul.common.error.ErrorCode;

public enum FileErrorCode implements ErrorCode {

    UNSUPPORTED_IMAGE(400, "FL001", "JPG · PNG · WEBP 사진만 올릴 수 있어요."),
    TOO_LARGE(413, "FL002", "사진이 너무 커요. 5MB 이하로 올려주세요."),
    STORAGE_FAILED(503, "FL003", "사진을 저장하지 못했어요. 잠시 후 다시 시도해주세요.");

    private final int status;
    private final String code;
    private final String message;

    FileErrorCode(int status, String code, String message) {
        this.status = status;
        this.code = code;
        this.message = message;
    }

    @Override
    public int status() {
        return status;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
