package com.coffeul.notification.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.AuthenticatedAccess;
import com.coffeul.auth.api.CustomerSessionApi;
import com.coffeul.auth.api.CustomerSessionLoggedOutEvent;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.member.api.MemberStatusApi;
import com.coffeul.member.api.MemberWithdrawnEvent;
import com.coffeul.notification.infrastructure.FcmDeviceRepository;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FcmDeviceRegistration {
    public static final String TOKEN_PATTERN = "[!-~]{1,1024}";

    private final FcmDeviceRepository devices;
    private final MemberStatusApi members;
    private final CustomerSessionApi sessions;

    public FcmDeviceRegistration(FcmDeviceRepository devices, MemberStatusApi members, CustomerSessionApi sessions) {
        this.devices = devices;
        this.members = members;
        this.sessions = sessions;
    }

    @Transactional
    public void register(AuthenticatedAccess access, String token) {
        AuthUser user = access.user();
        if (user.type() != AuthUser.SubjectType.MEMBER || user.role() != AuthUser.Role.CUSTOMER
                || !members.isActiveForUpdate(user.id())) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        if (!sessions.isActive(user.id(), access.sessionFamilyId())) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
        devices.register(user.id(), access.sessionFamilyId(), token);
    }

    @EventListener
    public void onLogout(CustomerSessionLoggedOutEvent event) {
        devices.deactivateFamily(event.memberId(), event.familyId());
    }

    @EventListener
    public void onWithdrawal(MemberWithdrawnEvent event) {
        devices.deactivateAll(event.memberId());
    }
}
