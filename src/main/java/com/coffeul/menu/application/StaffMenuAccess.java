package com.coffeul.menu.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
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
}
