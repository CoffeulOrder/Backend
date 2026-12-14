package com.coffeul.menu.presentation;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 메뉴 생성(POST)과 수정(PUT) 본문. 값 검증은 서비스가 필드별 오류(C001)로 돌려준다.
 * 수정은 name · price · description · imageKey · visible을 통째로 바꾸므로 imageKey를 빼면 사진이 지워지고
 * description을 빼면 설명이 지워진다. categoryId · optionGroups · visible은 빼면 그대로 둔다(생성은 visible 기본 true).
 */
public record MenuWriteRequest(
        @Schema(description = "메뉴 이름. 1~50자, 같은 매장에서 겹치지 않는다") String name,
        @Schema(description = "기본 가격(원). 1~999999 (0원 메뉴는 결제할 수 없어 받지 않는다)") Integer price,
        @Schema(description = "설명. 255자 이하, 비우면 설명 없음") String description,
        @Schema(description = "분류 ID. 생성에는 필수, 수정에서는 빼면 그대로. 주면 이 분류 하나로 바꾼다") Long categoryId,
        @Schema(description = "메뉴 사진 키(menu-images 업로드 응답의 imageKey). 수정에서 빼면 사진을 지운다") String imageKey,
        @Schema(description = "고객에게 보일지. false면 HIDDEN") Boolean visible,
        @Schema(description = "옵션 그룹 전체. 주면 메뉴의 옵션 그룹을 이 목록으로 맞추고(없는 그룹은 제거), 빼면 그대로 둔다")
        List<OptionGroupWriteRequest> optionGroups) {

    @Schema(name = "OptionGroupWrite")
    public record OptionGroupWriteRequest(
            @Schema(description = "그룹 이름. 1~30자, 한 메뉴 안에서 겹치지 않는다") String name,
            @Schema(description = "필수 선택 여부") Boolean required,
            @Schema(description = "최대 선택 수. 1~옵션 수. 빼면 기존 값(새 그룹은 1)") Integer maxSelect,
            @Schema(description = "옵션 1~20개") List<OptionWriteRequest> options) { }

    @Schema(name = "OptionWrite")
    public record OptionWriteRequest(
            @Schema(description = "옵션 이름. 1~30자, 그룹 안에서 겹치지 않는다") String name,
            @Schema(description = "추가금(원). 0~999999") Integer priceDelta) { }
}
