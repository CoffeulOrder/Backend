package com.coffeul.menu.presentation;

import java.util.List;

/**
 * MS-12 점주 메뉴 목록의 한 항목이자 메뉴 생성 · 수정 · 복구 응답. 숨김 메뉴를 포함하고 삭제된 메뉴는 뺀다.
 * price부터는 점주 앱의 메뉴 편집(B-2)이 쓴다. 사진이 없으면 imageKey · imageUrl은 null이고,
 * 분류가 없으면 categoryIds는 빈 배열이다.
 */
public record StaffMenuResponse(Long menuId, String name, String status, boolean soldOut,
                                List<OptionGroup> optionGroups, int price, String description,
                                String imageKey, String imageUrl, List<Long> categoryIds) {
    public record OptionGroup(Long optionGroupId, String name, List<Option> options, boolean required, int maxSelect) { }
    public record Option(Long optionItemId, String name, boolean soldOut, int priceDelta) { }
}
