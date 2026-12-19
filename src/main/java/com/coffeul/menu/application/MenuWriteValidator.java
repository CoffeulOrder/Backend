package com.coffeul.menu.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse.FieldError;
import com.coffeul.file.api.MenuImageKeys;
import com.coffeul.menu.presentation.MenuWriteRequest;
import com.coffeul.menu.presentation.MenuWriteRequest.OptionGroupWriteRequest;
import com.coffeul.menu.presentation.MenuWriteRequest.OptionWriteRequest;
import com.coffeul.menu.presentation.OptionGroupCreateRequest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 점주 앱 쓰기 요청의 형식 검증. 한도는 DB 컬럼 폭(menu_item.name 50 · description 255 · option 이름 30)과
 * 앱 입력 제한(가격 6자리)을 따른다 — 앱의 글자 수 제한(이름 20 · 설명 60)은 화면 쪽 제한이고,
 * 시드 메뉴 이름처럼 그보다 긴 기존 값도 다시 저장할 수 있어야 해서 서버는 DB 폭까지 허용한다.
 * 매장에 의존하는 검증(분류 소속 · 이름 중복 · 메뉴 소속)은 서비스가 한다.
 */
final class MenuWriteValidator {

    static final int NAME_MAX = 50;
    static final int DESCRIPTION_MAX = 255;
    /** PortOne이 0원 결제를 거절하므로 메뉴 기본가는 1원 이상이다. 옵션 추가금({@code priceDelta})은 0원도 된다. */
    static final int PRICE_MIN = 1;
    static final int PRICE_MAX = 999_999;
    static final int GROUP_NAME_MAX = 30;
    static final int OPTION_NAME_MAX = 30;
    static final int GROUPS_MAX = 10;
    static final int OPTIONS_MAX = 20;
    static final int MENU_IDS_MAX = 50;

    private MenuWriteValidator() {
    }

    static MenuDrafts.Menu menu(MenuWriteRequest request, long storeId, boolean creating) {
        List<FieldError> errors = new ArrayList<>();
        String name = requiredText(request.name(), "name", "메뉴 이름", NAME_MAX, errors);
        Integer price = request.price();
        if (price == null || price < PRICE_MIN || price > PRICE_MAX) {
            errors.add(new FieldError("price", "가격은 1원 이상 999,999원 이하로 입력해주세요."));
        }
        String description = optionalText(request.description(), "description", "설명", DESCRIPTION_MAX, errors);
        if (creating && request.categoryId() == null) {
            errors.add(new FieldError("categoryId", "분류를 선택해주세요."));
        }
        String imageKey = request.imageKey();
        if (creating) {
            // 수정에서는 저장된 키와 비교해야 해서 메뉴를 잠근 뒤 requireImageKeyAllowed가 검사한다.
            checkUploadedImageKey(imageKey, storeId, errors);
        }
        List<MenuDrafts.Group> groups = request.optionGroups() == null
                ? null : groups(request.optionGroups(), "optionGroups", errors);
        failIfAny(errors);
        return new MenuDrafts.Menu(name, price, description, request.categoryId(), imageKey, request.visible(), groups);
    }

    /**
     * 수정 요청의 사진 키 검사. 메뉴에 지금 저장된 키를 그대로 다시 보낸 것은 앱이 목록의 값을 되돌려 보낸 것이라
     * (업로드 형식이 아닌 시드 키도 포함해) 통과시키고, 다른 키일 때만 이 매장에서 올린 형식인지 본다.
     */
    static void requireImageKeyAllowed(String imageKey, String storedKey, long storeId) {
        if (imageKey == null || imageKey.equals(storedKey)) {
            return;
        }
        List<FieldError> errors = new ArrayList<>();
        checkUploadedImageKey(imageKey, storeId, errors);
        failIfAny(errors);
    }

    private static void checkUploadedImageKey(String imageKey, long storeId, List<FieldError> errors) {
        if (imageKey != null && !MenuImageKeys.belongsToStore(imageKey, storeId)) {
            errors.add(new FieldError("imageKey", "이 매장에서 올린 사진이 아니에요. 사진을 다시 올려주세요."));
        }
    }

    static MenuDrafts.GroupForMenus groupForMenus(OptionGroupCreateRequest request) {
        List<FieldError> errors = new ArrayList<>();
        Set<Long> menuIds = new LinkedHashSet<>();
        if (request.menuIds() == null || request.menuIds().isEmpty()) {
            errors.add(new FieldError("menuIds", "옵션 그룹을 붙일 메뉴를 하나 이상 골라주세요."));
        } else if (request.menuIds().size() > MENU_IDS_MAX) {
            errors.add(new FieldError("menuIds", "한 번에 " + MENU_IDS_MAX + "개 메뉴까지 붙일 수 있어요."));
        } else if (request.menuIds().stream().anyMatch(id -> id == null)) {
            errors.add(new FieldError("menuIds", "메뉴 번호가 올바르지 않아요."));
        } else {
            menuIds.addAll(request.menuIds());
        }
        MenuDrafts.Group group = null;
        if (request.group() == null) {
            errors.add(new FieldError("group", "옵션 그룹을 보내주세요."));
        } else {
            group = group(request.group(), "group", errors);
        }
        failIfAny(errors);
        return new MenuDrafts.GroupForMenus(group, List.copyOf(menuIds));
    }

    private static List<MenuDrafts.Group> groups(List<OptionGroupWriteRequest> requested, String path,
                                                  List<FieldError> errors) {
        if (requested.size() > GROUPS_MAX) {
            errors.add(new FieldError(path, "옵션 그룹은 메뉴마다 " + GROUPS_MAX + "개까지 둘 수 있어요."));
        }
        List<MenuDrafts.Group> groups = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < requested.size(); i++) {
            MenuDrafts.Group group = group(requested.get(i), path + "[" + i + "]", errors);
            if (group != null) {
                if (!names.add(key(group.name()))) {
                    errors.add(new FieldError(path, "같은 이름의 옵션 그룹을 두 번 보낼 수 없어요: " + group.name()));
                }
                groups.add(group);
            }
        }
        return groups;
    }

    private static MenuDrafts.Group group(OptionGroupWriteRequest request, String path, List<FieldError> errors) {
        if (request == null) {
            errors.add(new FieldError(path, "옵션 그룹이 비어 있어요."));
            return null;
        }
        String name = requiredText(request.name(), path + ".name", "옵션 그룹 이름", GROUP_NAME_MAX, errors);
        if (request.required() == null) {
            errors.add(new FieldError(path + ".required", "필수 선택 여부를 보내주세요."));
        }
        List<MenuDrafts.Option> options = new ArrayList<>();
        if (request.options() == null || request.options().isEmpty()) {
            errors.add(new FieldError(path + ".options", "옵션을 하나 이상 넣어주세요."));
        } else if (request.options().size() > OPTIONS_MAX) {
            errors.add(new FieldError(path + ".options", "옵션은 그룹마다 " + OPTIONS_MAX + "개까지 둘 수 있어요."));
        } else {
            Set<String> names = new HashSet<>();
            for (int i = 0; i < request.options().size(); i++) {
                MenuDrafts.Option option = option(request.options().get(i), path + ".options[" + i + "]", errors);
                if (option != null) {
                    if (!names.add(key(option.name()))) {
                        errors.add(new FieldError(path + ".options", "같은 이름의 옵션을 두 번 넣을 수 없어요: " + option.name()));
                    }
                    options.add(option);
                }
            }
        }
        Integer maxSelect = request.maxSelect();
        if (maxSelect != null && (maxSelect < 1 || maxSelect > Math.max(1, options.size()))) {
            errors.add(new FieldError(path + ".maxSelect", "최대 선택 수는 1개 이상, 옵션 수 이하여야 해요."));
        }
        if (name == null || request.required() == null) {
            return null;
        }
        return new MenuDrafts.Group(name, request.required(), maxSelect, options);
    }

    private static MenuDrafts.Option option(OptionWriteRequest request, String path, List<FieldError> errors) {
        if (request == null) {
            errors.add(new FieldError(path, "옵션이 비어 있어요."));
            return null;
        }
        String name = requiredText(request.name(), path + ".name", "옵션 이름", OPTION_NAME_MAX, errors);
        Integer priceDelta = request.priceDelta();
        if (priceDelta == null || priceDelta < 0 || priceDelta > PRICE_MAX) {
            errors.add(new FieldError(path + ".priceDelta", "추가금은 0원 이상 999,999원 이하로 입력해주세요."));
        }
        return name == null || priceDelta == null || priceDelta < 0 || priceDelta > PRICE_MAX
                ? null : new MenuDrafts.Option(name, priceDelta);
    }

    /** 앞뒤 공백을 지운 값. 비었거나 너무 길면 오류를 남기고 null. */
    private static String requiredText(String value, String field, String label, int max, List<FieldError> errors) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > max) {
            errors.add(new FieldError(field, label + "은 1~" + max + "자로 입력해주세요."));
            return null;
        }
        return trimmed;
    }

    /** 비면 null(없음). 너무 길면 오류를 남긴다. */
    private static String optionalText(String value, String field, String label, int max, List<FieldError> errors) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.codePointCount(0, trimmed.length()) > max) {
            errors.add(new FieldError(field, label + "은 " + max + "자 이하로 입력해주세요."));
            return null;
        }
        return trimmed;
    }

    /** DB 콜레이션(utf8mb4_0900_ai_ci)이 대소문자를 구분하지 않으므로 같은 기준으로 겹침을 본다. */
    static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static void failIfAny(List<FieldError> errors) {
        if (!errors.isEmpty()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, errors.get(0).reason(), errors);
        }
    }
}
