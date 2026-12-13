package com.coffeul.menu.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse.FieldError;
import com.coffeul.menu.api.MenuErrorCode;
import com.coffeul.menu.domain.MenuItem;
import com.coffeul.menu.domain.MenuItemCategoryLink;
import com.coffeul.menu.infrastructure.CategoryRepository;
import com.coffeul.menu.infrastructure.MenuItemCategoryLinkRepository;
import com.coffeul.menu.infrastructure.MenuItemRepository;
import com.coffeul.menu.presentation.MenuWriteRequest;
import com.coffeul.menu.presentation.OptionGroupCreateRequest;
import com.coffeul.menu.presentation.OptionGroupCreatedResponse;
import com.coffeul.menu.presentation.StaffMenuResponse;
import com.coffeul.store.api.StorePinErrorCode;
import com.coffeul.store.api.StorePinVerificationPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * 점주 앱 메뉴 편집(B-2): 생성 · 수정 · 삭제 · 복구와 옵션 그룹 생성.
 * 모든 쓰기는 같은 순서로 막는다 — 매장 권한(401/403/404) → 매장 2차 비밀번호 증명(PIN001) →
 * 영업 중 거절(MN004) → 입력 검증(C001) → 메뉴 소속(MN001) → 이름 중복(MN003). 수정에서 사진 키를 바꾸는지는
 * 저장된 키와 비교해야 해서 메뉴 소속 확인 뒤에 검사한다.
 * 메뉴 행을 PESSIMISTIC_WRITE로 잠가 같은 메뉴를 동시에 고치지 못하게 하고, 영업 상태는 공유 잠금으로 읽어
 * 편집이 끝나기 전에 매장이 열리지 않게 한다. 락을 쥔 뒤의 옵션 읽기는 잠금 읽기라 락 대기 중 커밋된 것도 본다.
 */
@Service
public class StaffMenuEditService {
    private final StaffMenuAccess access;
    private final ObjectProvider<StorePinVerificationPort> pinVerification;
    private final MenuItemRepository menus;
    private final CategoryRepository categories;
    private final MenuItemCategoryLinkRepository categoryLinks;
    private final MenuOptionEditor optionEditor;
    private final StaffMenuAssembler assembler;

    public StaffMenuEditService(StaffMenuAccess access, ObjectProvider<StorePinVerificationPort> pinVerification,
                                MenuItemRepository menus, CategoryRepository categories,
                                MenuItemCategoryLinkRepository categoryLinks, MenuOptionEditor optionEditor,
                                StaffMenuAssembler assembler) {
        this.access = access;
        this.pinVerification = pinVerification;
        this.menus = menus;
        this.categories = categories;
        this.categoryLinks = categoryLinks;
        this.optionEditor = optionEditor;
        this.assembler = assembler;
    }

    @Transactional
    public StaffMenuResponse createMenu(AuthUser staff, Long storeId, String proof, MenuWriteRequest request) {
        authorizeWrite(staff, storeId, proof);
        MenuDrafts.Menu draft = MenuWriteValidator.menu(request, storeId, true);
        requireCategory(storeId, draft.categoryId());
        requireNameFree(storeId, draft.name(), null);

        return guarded(() -> {
            MenuItem menu = MenuItem.create(storeId, draft.name(), draft.description(), draft.price(), draft.imageKey(),
                    draft.visible() == null || draft.visible(), menus.findMaxSortOrder(storeId) + 1);
            menus.saveAndFlush(menu);
            categoryLinks.save(new MenuItemCategoryLink(menu.getId(), draft.categoryId(), menu.getSortOrder()));
            if (draft.groups() != null) {
                optionEditor.replaceGroups(menu.getId(), draft.groups());
            }
            return flushed(menu);
        });
    }

    @Transactional
    public StaffMenuResponse updateMenu(AuthUser staff, Long storeId, Long menuId, String proof,
                                        MenuWriteRequest request) {
        authorizeWrite(staff, storeId, proof);
        MenuDrafts.Menu draft = MenuWriteValidator.menu(request, storeId, false);
        MenuItem menu = lockLive(storeId, menuId);
        MenuWriteValidator.requireImageKeyAllowed(draft.imageKey(), menu.getImageKey(), storeId);
        if (draft.categoryId() != null) {
            requireCategory(storeId, draft.categoryId());
        }
        requireNameFree(storeId, draft.name(), menu.getId());

        return guarded(() -> {
            menu.edit(draft.name(), draft.description(), draft.price(), draft.imageKey());
            if (draft.visible() != null) {
                menu.changeVisibility(draft.visible());
            }
            if (draft.categoryId() != null) {
                replaceCategory(menu, draft.categoryId());
            }
            if (draft.groups() != null) {
                optionEditor.replaceGroups(menu.getId(), draft.groups());
            }
            return flushed(menu);
        });
    }

    @Transactional
    public void deleteMenu(AuthUser staff, Long storeId, Long menuId, String proof) {
        authorizeWrite(staff, storeId, proof);
        MenuItem menu = lockLive(storeId, menuId);
        guarded(() -> {
            menu.markDeleted();
            return flushed(menu);
        });
    }

    @Transactional
    public StaffMenuResponse restoreMenu(AuthUser staff, Long storeId, Long menuId, String proof) {
        authorizeWrite(staff, storeId, proof);
        MenuItem menu = menus.findAnyForUpdate(storeId, menuId)
                .orElseThrow(() -> new BusinessException(MenuErrorCode.MENU_NOT_FOUND));
        if (!menu.isDeleted()) {
            throw new BusinessException(MenuErrorCode.NOT_DELETED);
        }
        // 삭제된 동안 같은 이름의 새 메뉴가 생겼으면 이름이 겹치므로 되살릴 수 없다.
        requireNameFree(storeId, menu.getName(), menu.getId());
        return guarded(() -> {
            menu.restore();
            return flushed(menu);
        });
    }

    /** 옵션 그룹을 menuIds의 모든 메뉴에 복제해 붙인다. 하나라도 실패하면 아무것도 만들지 않는다. */
    @Transactional
    public OptionGroupCreatedResponse addOptionGroup(AuthUser staff, Long storeId, String proof,
                                                     OptionGroupCreateRequest request) {
        authorizeWrite(staff, storeId, proof);
        MenuDrafts.GroupForMenus draft = MenuWriteValidator.groupForMenus(request);
        // 메뉴는 번호 오름차순으로 잠가, 같은 메뉴를 겹쳐 고치는 요청끼리 교착되지 않게 한다.
        Map<Long, MenuItem> locked = new HashMap<>();
        for (Long menuId : new TreeSet<>(draft.menuIds())) {
            locked.put(menuId, lockLive(storeId, menuId));
        }
        return guarded(() -> {
            List<OptionGroupCreatedResponse.Created> created = new ArrayList<>();
            for (Long menuId : draft.menuIds()) {
                created.add(new OptionGroupCreatedResponse.Created(menuId,
                        optionEditor.addGroup(locked.get(menuId).getId(), draft.group())));
            }
            menus.flush();
            return new OptionGroupCreatedResponse(created);
        });
    }

    private void authorizeWrite(AuthUser staff, Long storeId, String proof) {
        access.requireAccess(staff, storeId);
        if (proof == null || proof.isBlank()) {
            throw new BusinessException(StorePinErrorCode.INVALID_PROOF);
        }
        StorePinVerificationPort verifier = pinVerification.getIfAvailable();
        if (verifier == null) {
            throw new BusinessException(StorePinErrorCode.VERIFICATION_UNAVAILABLE);
        }
        verifier.requireProof(staff, storeId, StorePinVerificationPort.Scope.MENU_WRITE, proof);
        access.requireStoreClosed(storeId);
    }

    private MenuItem lockLive(Long storeId, Long menuId) {
        return menus.findForUpdate(storeId, menuId)
                .orElseThrow(() -> new BusinessException(MenuErrorCode.MENU_NOT_FOUND));
    }

    private void requireCategory(Long storeId, Long categoryId) {
        if (categoryId != null && categories.findByIdAndStoreId(categoryId, storeId).isEmpty()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, "이 매장의 분류가 아니에요.",
                    List.of(new FieldError("categoryId", "이 매장의 분류가 아니에요.")));
        }
    }

    /** 같은 매장에서 삭제되지 않은(숨김 포함) 다른 메뉴가 이 이름을 쓰면 거절한다. */
    private void requireNameFree(Long storeId, String name, Long selfId) {
        boolean taken = menus.findNotDeletedByName(storeId, name).stream()
                .anyMatch(other -> !other.getId().equals(selfId));
        if (taken) {
            throw new BusinessException(MenuErrorCode.DUPLICATE_NAME, "같은 이름의 메뉴가 이미 있어요: " + name);
        }
    }

    /** 메뉴의 분류를 이 하나로 바꾼다(직원이 만드는 메뉴는 분류 하나, B19). 이미 이 하나뿐이면 그대로 둔다. */
    private void replaceCategory(MenuItem menu, Long categoryId) {
        List<MenuItemCategoryLink> current = categoryLinks.findByMenuItemIds(List.of(menu.getId()));
        if (current.size() == 1 && current.get(0).getCategoryId().equals(categoryId)) {
            return;
        }
        categoryLinks.deleteAll(current);
        categoryLinks.flush();
        categoryLinks.save(new MenuItemCategoryLink(menu.getId(), categoryId, menu.getSortOrder()));
    }

    private StaffMenuResponse flushed(MenuItem menu) {
        menus.flush();
        return assembler.assemble(menu);
    }

    /**
     * 유니크 키(메뉴 · 그룹 · 옵션 이름)가 막은 동시 요청이나 DB 콜레이션만 아는 이름 겹침(악센트 무시 등)을
     * 이름 중복(MN003)으로 돌려준다. 던지면 트랜잭션은 롤백된다.
     */
    private <T> T guarded(Supplier<T> action) {
        try {
            return action.get();
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(MenuErrorCode.DUPLICATE_NAME);
        }
    }
}
