package com.coffeul.store.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.RefreshTokenRevoker;
import com.coffeul.auth.api.TokenIssuer;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.domain.StaffAccount;
import com.coffeul.store.infrastructure.StaffAccountRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * B10 직원 임시 비밀번호.
 * <ul>
 *   <li>사장님이 같은 사업자의 직원 비밀번호를 초기화하면 임시 비밀번호를 한 번만 보여주고 임시 표시를 켠다.</li>
 *   <li>직원 로그인 응답의 {@code staff.temporaryPassword}로 앱에 알린다.</li>
 *   <li>본인이 비밀번호를 바꾸면 임시 표시를 끈다.</li>
 * </ul>
 * 두 경우 모두 그 계정의 기존 refresh 토큰을 전부 폐기한다.
 */
@Service
public class StaffPasswordService {

    private final StaffAccountRepository accounts;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenRevoker refreshTokens;
    private final TokenIssuer tokenIssuer;

    public StaffPasswordService(StaffAccountRepository accounts, PasswordEncoder passwordEncoder,
                                RefreshTokenRevoker refreshTokens, TokenIssuer tokenIssuer) {
        this.accounts = accounts;
        this.passwordEncoder = passwordEncoder;
        this.refreshTokens = refreshTokens;
        this.tokenIssuer = tokenIssuer;
    }

    public record TemporaryPassword(Long staffAccountId, String loginId, String password) {
    }

    /** 본인 비밀번호 변경. 성공하면 임시 표시를 끄고, 기존 세션을 모두 끊은 뒤 이 기기에 새 토큰을 준다. */
    @Transactional
    public TokenIssuer.TokenPair change(AuthUser actor, String currentPassword, String newPassword) {
        StaffAccount account = currentAccountForUpdate(actor);
        if (!passwordEncoder.matches(currentPassword, account.getPasswordHash())) {
            throw new BusinessException(StaffPasswordErrorCode.CURRENT_PASSWORD_MISMATCH);
        }
        if (!StaffPasswordRules.isValid(newPassword)) {
            throw new BusinessException(StaffPasswordErrorCode.POLICY_VIOLATION);
        }
        if (passwordEncoder.matches(newPassword, account.getPasswordHash())) {
            throw new BusinessException(StaffPasswordErrorCode.SAME_AS_CURRENT);
        }
        account.changePassword(passwordEncoder.encode(newPassword));
        refreshTokens.revokeAllForStaff(account.getId());
        return tokenIssuer.issue(actor);
    }

    /** 사장님이 같은 사업자의 직원(STAFF) 비밀번호를 임시 비밀번호로 초기화한다. 임시 비밀번호는 이 응답에서만 볼 수 있다. */
    @Transactional
    public TemporaryPassword resetToTemporary(AuthUser actor, Long targetAccountId) {
        if (actor.type() != AuthUser.SubjectType.STAFF || actor.role() != AuthUser.Role.OWNER) {
            throw new BusinessException(StoreErrorCode.FORBIDDEN, "직원 비밀번호 초기화는 사장님만 할 수 있어요.");
        }
        StaffAccount owner = currentAccountForUpdate(actor);
        StaffAccount target = accounts.findByIdForUpdate(targetAccountId)
                .filter(account -> owner.getMerchantId() != null
                        && Objects.equals(account.getMerchantId(), owner.getMerchantId()))
                .orElseThrow(() -> new BusinessException(StaffPasswordErrorCode.ACCOUNT_NOT_FOUND));
        if (!"STAFF".equals(target.getRole())) {
            throw new BusinessException(StoreErrorCode.FORBIDDEN, "직원 계정의 비밀번호만 초기화할 수 있어요.");
        }
        String password = StaffPasswordRules.generateTemporary();
        target.issueTemporaryPassword(passwordEncoder.encode(password));
        refreshTokens.revokeAllForStaff(target.getId());
        return new TemporaryPassword(target.getId(), target.getLoginId(), password);
    }

    /** 토큰을 받은 뒤 정지 · 역할 변경 · 사업자 변경이 있었으면 막는다. */
    private StaffAccount currentAccountForUpdate(AuthUser actor) {
        if (actor.type() != AuthUser.SubjectType.STAFF) {
            throw new BusinessException(StoreErrorCode.FORBIDDEN);
        }
        return accounts.findByIdForUpdate(actor.id())
                .filter(account -> account.isActive() && account.getRole().equals(actor.role().name())
                        && Objects.equals(account.getMerchantId(), actor.merchantId()))
                .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHORIZED));
    }
}
