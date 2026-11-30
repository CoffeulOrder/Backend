package com.coffeul.file.presentation;

/**
 * @param imageKey 메뉴 등록 · 수정 API에 넘길 값. DB에는 이 키만 저장된다.
 * @param imageUrl 방금 올린 사진을 바로 보여줄 때 쓰는 주소.
 */
public record MenuImageUploadResponse(String imageKey, String imageUrl) {
}
