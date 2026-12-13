package com.coffeul.menu.presentation;

import java.util.List;

/** 요청한 menuIds 순서대로, 메뉴마다 만들어진 옵션 그룹. */
public record OptionGroupCreatedResponse(List<Created> createdGroups) {
    public record Created(Long menuId, Long optionGroupId) { }
}
