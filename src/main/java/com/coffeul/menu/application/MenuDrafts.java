package com.coffeul.menu.application;

import java.util.List;

/** 검증과 정리(공백 제거)를 마친 점주 앱 쓰기 요청. */
final class MenuDrafts {

    private MenuDrafts() {
    }

    record Option(String name, int priceDelta) { }

    /** maxSelect가 null이면 기존 그룹의 값을 유지하고, 새 그룹은 1이다. */
    record Group(String name, boolean required, Integer maxSelect, List<Option> options) { }

    /** visible · categoryId · groups는 null이면 "그대로 둔다"(생성은 visible 기본 true). */
    record Menu(String name, int price, String description, Long categoryId, String imageKey, Boolean visible,
                List<Group> groups) { }

    record GroupForMenus(Group group, List<Long> menuIds) { }
}
