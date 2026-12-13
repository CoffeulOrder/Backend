package com.coffeul.menu.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.menu.api.MenuErrorCode;
import com.coffeul.store.api.StoreAccessPolicy;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StoreQueryApi;
import com.coffeul.store.api.StoreView;
import org.springframework.stereotype.Component;

import java.util.Objects;

/** 점주 메뉴 API 공통 권한 판정: 활성 OWNER · STAFF 계정이고 그 매장에 접근할 수 있어야 한다. */
@Component
class StaffMenuAccess {
    private final StaffCredentialPort staffAccounts;
    private final StoreQueryApi stores;
    private final StoreAccessPolicy access;

    StaffMenuAccess(StaffCredentialPort staffAccounts, StoreQueryApi stores, StoreAccessPolicy access) {
        this.staffAccounts = staffAccounts;
        this.stores = stores;
        this.access = access;
    }

    StoreView requireAccess(AuthUser staff, Long storeId) {
        if (staff.type() != AuthUser.SubjectType.STAFF
                || (staff.role() != AuthUser.Role.OWNER && staff.role() != AuthUser.Role.STAFF)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        staffAccounts.findById(staff.id())
                .filter(account -> account.active() && account.role().equals(staff.role().name())
                        && Objects.equals(account.merchantId(), staff.merchantId()))
                .orElseThrow(() -> new BusinessException(StoreErrorCode.FORBIDDEN));
        StoreView store = stores.findById(storeId).orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
        access.check(staff, storeId);
        return store;
    }

    /**
     * 매장이 마감(CLOSED) 상태여야 편집할 수 있다. 상태를 공유 잠금으로 읽어 이 트랜잭션이 끝날 때까지 재오픈이
     * 기다리게 하므로, 확인한 뒤 메뉴 락을 기다리는 사이 매장이 열려도 영업 중 편집이 커밋되지 않는다.
     */
    void requireStoreClosed(Long storeId) {
        String status = stores.findStatusForShare(storeId)
                .orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
        if (!"CLOSED".equals(status)) {
            throw new BusinessException(MenuErrorCode.STORE_NOT_CLOSED);
        }
    }
}
