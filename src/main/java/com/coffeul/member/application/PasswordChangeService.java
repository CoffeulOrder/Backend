package com.coffeul.member.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.RefreshTokenRevoker;
import com.coffeul.auth.api.StudentTerm;
import com.coffeul.auth.api.TokenIssuer;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.member.domain.Member;
import com.coffeul.member.domain.PasswordPolicy;
import com.coffeul.member.infrastructure.MemberRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/** SM-5(비밀번호 변경) — REQ-U-005. */
@Service
public class PasswordChangeService {

    private final MemberRepository memberRepository;
    private final RefreshTokenRevoker refreshTokenRevoker;
    private final PasswordEncoder passwordEncoder;
    private final TokenIssuer tokenIssuer;

    public PasswordChangeService(MemberRepository memberRepository,
                                  RefreshTokenRevoker refreshTokenRevoker,
                                  PasswordEncoder passwordEncoder, TokenIssuer tokenIssuer) {
        this.memberRepository = memberRepository;
        this.refreshTokenRevoker = refreshTokenRevoker;
        this.passwordEncoder = passwordEncoder;
        this.tokenIssuer = tokenIssuer;
    }

    /** 비밀번호 변경과 refresh 폐기는 한 트랜잭션 — 바꿨는데 기존 세션이 살아 있는 중간 상태를 만들지 않는다. */
    @Transactional
    public TokenIssuer.TokenPair change(Long memberId, String currentPassword, String newPassword) {
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHORIZED));

        // 탈퇴 회원은 password_hash가 NULL이라 아래 matches에서 어차피 걸리지만, 그 경우 U004("현재 비밀번호가
        // 올바르지 않아요")는 오해를 부른다. 계정 자체가 못 쓰는 상태라는 뜻의 C002로 먼저 막는다.
        if (!member.isActive()) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
        if (!passwordEncoder.matches(currentPassword, member.getPasswordHash())) {
            throw new BusinessException(MemberErrorCode.PASSWORD_MISMATCH);
        }
        if (!PasswordPolicy.isValid(newPassword)) {
            throw new BusinessException(MemberErrorCode.PASSWORD_POLICY_VIOLATION);
        }

        String newPasswordHash = passwordEncoder.encode(newPassword);
        Instant now = Instant.now();
        if (!member.isAppReview() && !StudentTerm.at(now).contains(member.getStudentVerifiedAt())) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
        member.changePassword(newPasswordHash);

        // 기존 refresh 계열을 모두 폐기하고 현재 요청에만 새 계열을 발급한다.
        refreshTokenRevoker.revokeAllForMember(member.getId());
        return tokenIssuer.issue(new AuthUser(member.getId(), AuthUser.SubjectType.MEMBER,
                AuthUser.Role.CUSTOMER, member.getSchoolId(), null, member.isAppReview()), now);
    }
}
