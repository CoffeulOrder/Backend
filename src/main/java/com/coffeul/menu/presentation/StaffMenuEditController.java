package com.coffeul.menu.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.menu.application.StaffMenuEditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 점주(매장) 앱 메뉴 편집(B-2). 활성 OWNER · 배정된 STAFF의 Bearer 인증과 메뉴 수정용 매장 PIN 증명
 * (헤더 X-Store-Pin-Proof)이 필요하고, 매장이 마감(CLOSED) 상태일 때만 바꿀 수 있다.
 */
@RestController
public class StaffMenuEditController {
    private static final String PIN_PROOF = "X-Store-Pin-Proof";

    private final StaffMenuEditService service;

    public StaffMenuEditController(StaffMenuEditService service) {
        this.service = service;
    }

    @Operation(summary = "메뉴 생성",
            description = "직원 Bearer 인증과 메뉴 수정용 매장 PIN 증명이 필요하고 매장이 마감 상태여야 합니다. "
                    + "분류(categoryId)는 필수이고, optionGroups를 주면 그 옵션 그룹을 함께 만듭니다.")
    @PostMapping("/api/v1/staff/stores/{storeId}/menus")
    public ResponseEntity<ApiResponse<StaffMenuResponse>> create(
            @Parameter(hidden = true) AuthUser staff,
            @PathVariable Long storeId,
            @Parameter(required = true) @RequestHeader(value = PIN_PROOF, required = false) String proof,
            @RequestBody MenuWriteRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("메뉴를 추가했어요.", service.createMenu(staff, storeId, proof, request)));
    }

    @Operation(summary = "메뉴 수정",
            description = "이름·가격·설명·사진·공개 여부를 통째로 바꿉니다(imageKey·description을 빼면 지웁니다). "
                    + "categoryId·optionGroups는 빼면 그대로 둡니다.")
    @PutMapping("/api/v1/staff/stores/{storeId}/menus/{menuId}")
    public ApiResponse<StaffMenuResponse> update(
            @Parameter(hidden = true) AuthUser staff,
            @PathVariable Long storeId,
            @PathVariable Long menuId,
            @Parameter(required = true) @RequestHeader(value = PIN_PROOF, required = false) String proof,
            @RequestBody MenuWriteRequest request) {
        return ApiResponse.success("메뉴를 고쳤어요.", service.updateMenu(staff, storeId, menuId, proof, request));
    }

    @Operation(summary = "메뉴 삭제",
            description = "메뉴를 지운 것으로 표시합니다. 점주 목록·고객 화면·주문에서 사라지고 이름은 다시 쓸 수 있으며, "
                    + "지난 주문은 그대로 남습니다. 복구 API로 되돌릴 수 있습니다.")
    @DeleteMapping("/api/v1/staff/stores/{storeId}/menus/{menuId}")
    public ApiResponse<Void> delete(
            @Parameter(hidden = true) AuthUser staff,
            @PathVariable Long storeId,
            @PathVariable Long menuId,
            @Parameter(required = true) @RequestHeader(value = PIN_PROOF, required = false) String proof) {
        service.deleteMenu(staff, storeId, menuId, proof);
        return ApiResponse.success("메뉴를 삭제했어요.");
    }

    @Operation(summary = "삭제한 메뉴 복구",
            description = "삭제 직전 상태(공개·숨김)로 되돌립니다. 삭제된 메뉴가 아니면 MN005, 같은 이름의 메뉴가 생겼으면 MN003입니다.")
    @PostMapping("/api/v1/staff/stores/{storeId}/menus/{menuId}/restore")
    public ApiResponse<StaffMenuResponse> restore(
            @Parameter(hidden = true) AuthUser staff,
            @PathVariable Long storeId,
            @PathVariable Long menuId,
            @Parameter(required = true) @RequestHeader(value = PIN_PROOF, required = false) String proof) {
        return ApiResponse.success("메뉴를 되돌렸어요.", service.restoreMenu(staff, storeId, menuId, proof));
    }

    @Operation(summary = "옵션 그룹 생성",
            description = "옵션 그룹은 메뉴 소유라서 menuIds의 메뉴마다 복제본을 만듭니다. "
                    + "한 메뉴라도 이 매장의 메뉴가 아니거나 같은 이름의 그룹이 있으면 아무것도 만들지 않습니다.")
    @PostMapping("/api/v1/staff/stores/{storeId}/option-groups")
    public ResponseEntity<ApiResponse<OptionGroupCreatedResponse>> createOptionGroup(
            @Parameter(hidden = true) AuthUser staff,
            @PathVariable Long storeId,
            @Parameter(required = true) @RequestHeader(value = PIN_PROOF, required = false) String proof,
            @RequestBody OptionGroupCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("옵션 그룹을 추가했어요.",
                service.addOptionGroup(staff, storeId, proof, request)));
    }
}
