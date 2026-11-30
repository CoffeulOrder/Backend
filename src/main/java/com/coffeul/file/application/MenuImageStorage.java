package com.coffeul.file.application;

/** 사진을 실제로 두는 곳. 운영은 S3, 로컬 · 테스트는 디스크 (coffeul.file.storage). */
public interface MenuImageStorage {

    /** 실패하면 {@link MenuImageStorageException}. 같은 키로 다시 부르면 덮어쓴다(키는 매번 새로 만들어 실제로는 겹치지 않는다). */
    void store(String key, byte[] content, String contentType);
}
