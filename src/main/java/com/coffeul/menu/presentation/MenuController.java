package com.coffeul.menu.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.menu.application.MenuQueryService;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StoreQueryApi;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

/** MS-9 · MS-10 · MS-11 고객 메뉴 조회. */
@RestController
public class MenuController {

    private final MenuQueryService menuQueryService;
    private final StoreQueryApi storeQueryApi;

    public MenuController(MenuQueryService menuQueryService, StoreQueryApi storeQueryApi) {
        this.menuQueryService = menuQueryService;
        this.storeQueryApi = storeQueryApi;
    }

    @GetMapping("/api/v1/stores/{storeId}/categories")
    public ApiResponse<List<CategoryResponse>> categories(@Parameter(hidden = true) Optional<AuthUser> authUser,
                                                           @PathVariable Long storeId) {
        requireStore(storeId, authUser.filter(MenuController::isCustomer).map(AuthUser::id).orElse(null));
        return ApiResponse.success("카테고리를 불러왔어요.", menuQueryService.listCategories(storeId));
    }

    @GetMapping("/api/v1/stores/{storeId}/menus")
    public ApiResponse<List<MenuResponse>> menus(@Parameter(hidden = true) Optional<AuthUser> authUser,
                                                 @PathVariable Long storeId,
                                                 @RequestParam(required = false) Long categoryId) {
        requireStore(storeId, authUser.filter(MenuController::isCustomer).map(AuthUser::id).orElse(null));
        return ApiResponse.success("메뉴를 불러왔어요.", menuQueryService.listMenus(storeId, categoryId));
    }

    @GetMapping("/api/v1/stores/{storeId}/menus/{menuId}")
    public ApiResponse<MenuDetailResponse> detail(AuthUser authUser, @PathVariable Long storeId,
                                                   @PathVariable Long menuId) {
        if (!isCustomer(authUser)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        requireStore(storeId, authUser.id());
        return ApiResponse.success("메뉴 정보를 불러왔어요.", menuQueryService.detail(storeId, menuId));
    }

    private void requireStore(Long storeId, Long memberId) {
        storeQueryApi.findForCustomer(storeId, memberId)
                .orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
    }

    private static boolean isCustomer(AuthUser user) {
        return user.type() == AuthUser.SubjectType.MEMBER && user.role() == AuthUser.Role.CUSTOMER;
    }
}
