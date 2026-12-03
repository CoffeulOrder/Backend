package com.coffeul.order.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.store.api.StoreAccessPolicy;
import com.coffeul.store.api.StoreErrorCode;
import org.springframework.stereotype.Component;

import java.util.Objects;

/** 주문 읽기에서도 토큰 발급 후 변경된 직원 상태·역할·사업자와 매장 배정을 확인한다. */
@Component
public class OrderStaffReadAccess {

    private final StaffCredentialPort staffAccounts;
    private final StoreAccessPolicy storeAccessPolicy;

    public OrderStaffReadAccess(StaffCredentialPort staffAccounts, StoreAccessPolicy storeAccessPolicy) {
        this.staffAccounts = staffAccounts;
        this.storeAccessPolicy = storeAccessPolicy;
    }

    public void requireActiveStaff(AuthUser staff) {
        if (staff.type() != AuthUser.SubjectType.STAFF
                || (staff.role() != AuthUser.Role.STAFF && staff.role() != AuthUser.Role.OWNER)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        requireCurrentAccount(staff);
    }

    public void requireActiveRefundOperator(AuthUser user) {
        if (user.type() == AuthUser.SubjectType.STAFF && user.role() == AuthUser.Role.ADMIN) {
            requireCurrentAccount(user);
        } else {
            requireActiveStaff(user);
        }
    }

    private void requireCurrentAccount(AuthUser staff) {
        staffAccounts.findById(staff.id())
                .filter(account -> account.active() && account.role().equals(staff.role().name())
                        && Objects.equals(account.merchantId(), staff.merchantId()))
                .orElseThrow(() -> new BusinessException(StoreErrorCode.FORBIDDEN));
    }

    public void checkStore(AuthUser staff, Long storeId) {
        storeAccessPolicy.check(staff, storeId);
    }
}
