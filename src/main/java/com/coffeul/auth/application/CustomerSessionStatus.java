package com.coffeul.auth.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.CustomerSessionApi;
import com.coffeul.auth.infrastructure.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
class CustomerSessionStatus implements CustomerSessionApi {
    private final RefreshTokenRepository refreshTokens;

    CustomerSessionStatus(RefreshTokenRepository refreshTokens) {
        this.refreshTokens = refreshTokens;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isActive(long memberId, String familyId) {
        return familyId != null && refreshTokens
                .findFirstByFamilyIdAndSubjectTypeAndSubjectIdAndRevokedAtIsNullAndExpiresAtAfter(
                        familyId, AuthUser.SubjectType.MEMBER.name(), memberId, Instant.now()).isPresent();
    }
}
