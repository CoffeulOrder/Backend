package com.coffeul.member.infrastructure;

import com.coffeul.auth.api.MemberCredentialPort;
import com.coffeul.member.domain.Member;
import com.coffeul.verification.api.EmailVerificationApi;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/** auth가 MS-1(고객 로그인)에서 회원 자격을 조회할 때 쓰는 어댑터 (rules.py AUTH_SPEC: 역방향 포트). */
@Component
public class MemberCredentialPortImpl implements MemberCredentialPort {

    private final MemberRepository memberRepository;
    private final EmailVerificationApi verification;

    public MemberCredentialPortImpl(MemberRepository memberRepository, EmailVerificationApi verification) {
        this.memberRepository = memberRepository;
        this.verification = verification;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MemberCredential> findByEmail(String email) {
        return memberRepository.findByEmail(email).map(this::toCredential);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MemberCredential> findById(Long memberId) {
        return memberRepository.findById(memberId).map(this::toCredential);
    }

    @Override
    @Transactional
    public Optional<MemberCredential> findByEmailForUpdate(String email) {
        return memberRepository.findByEmailForUpdate(email).map(this::toCredential);
    }

    @Override
    @Transactional
    public Optional<MemberCredential> findByIdForUpdate(Long memberId) {
        return memberRepository.findByIdForUpdate(memberId).map(this::toCredential);
    }

    @Override
    @Transactional
    public void recordLoginSuccess(Long memberId, Instant now) {
        memberRepository.findById(memberId).ifPresent(member -> member.recordLoginSuccess(now));
    }

    @Override
    @Transactional
    public void recordLoginFailure(Long memberId, Instant now, Instant lockedUntil) {
        memberRepository.findById(memberId).ifPresent(member -> member.recordLoginFailure(lockedUntil));
    }

    @Override
    @Transactional
    public boolean tryReverifyStudent(Long memberId, String token, Instant termStartedAt, Instant now) {
        Member member = memberRepository.findByIdForUpdate(memberId).orElseThrow();
        if (!verification.tryConsumeStudentReverification(token, member.getEmail(), member.getSchoolId(), termStartedAt, now)) {
            return false;
        }
        member.recordStudentVerification(now);
        return true;
    }

    private MemberCredential toCredential(Member member) {
        return new MemberCredential(member.getId(), member.getSchoolId(), member.getDisplayName(), member.getNickname(),
                member.getPasswordHash(), member.isActive(), member.getFailedLoginCount(), member.getLockedUntil(),
                member.getStudentVerifiedAt(), member.isAppReview());
    }
}
