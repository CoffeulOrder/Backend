package com.coffeul.menu.presentation;

import com.coffeul.menu.presentation.MenuWriteRequest.OptionGroupWriteRequest;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 옵션 그룹을 여러 메뉴에 한 번에 붙인다. 옵션 그룹은 메뉴 소유라서 메뉴마다 복제본이 생긴다. */
public record OptionGroupCreateRequest(
        OptionGroupWriteRequest group,
        @Schema(description = "붙일 메뉴 ID 1~50개. 하나라도 이 매장의 삭제되지 않은 메뉴가 아니면 전체 실패") List<Long> menuIds) {
}
