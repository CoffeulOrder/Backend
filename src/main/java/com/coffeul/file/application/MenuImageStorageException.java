package com.coffeul.file.application;

/** 저장소(S3 · 디스크) 쪽 실패. 서비스가 FL003으로 바꾼다. */
public class MenuImageStorageException extends RuntimeException {

    public MenuImageStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
