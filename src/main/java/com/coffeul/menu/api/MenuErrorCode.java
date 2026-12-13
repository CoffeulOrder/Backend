package com.coffeul.menu.api;

import com.coffeul.common.error.ErrorCode;

/**
 * 점주 앱 메뉴 편집(B-2) 오류 코드. MN001은 주문 생성(OrderErrorCode)과 같은 코드·문구다.
 * 앱은 C001 · MN001 · MN002 · MN003의 서버 문구를 그대로 보여 주므로 MN004 · MN005는 앱에서 일반 실패로 보일 수 있다.
 */
public enum MenuErrorCode implements ErrorCode {

    MENU_NOT_FOUND(404, "MN001", "메뉴를 찾을 수 없어요."),
    DUPLICATE_NAME(409, "MN003", "같은 이름이 이미 있어요."),
    STORE_NOT_CLOSED(409, "MN004", "마감한 뒤에 바꿀 수 있어요."),
    NOT_DELETED(409, "MN005", "삭제된 메뉴가 아니에요.");

    private final int status;
    private final String code;
    private final String message;

    MenuErrorCode(int status, String code, String message) {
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
