package com.coffeul.verification.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.verification.api.VerificationErrorCode;
import com.coffeul.verification.api.EmailVerificationApi;
import com.coffeul.verification.api.VerificationPurpose;
import com.coffeul.verification.domain.EmailVerification;
import com.coffeul.verification.domain.SchoolEmailDomain;
import com.coffeul.verification.infrastructure.EmailVerificationRepository;
import com.coffeul.verification.infrastructure.SchoolEmailDomainRepository;
import com.coffeul.verification.infrastructure.VerificationHasher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/**
 * 인증 토큰 소비 (REQ-EV-005). 회원가입 · 비밀번호 재설정 · 재학생 재인증에서 호출한다.
 * <p>호출자의 트랜잭션에 참여한다 — 가입이 실패하면 토큰도 쓰이지 않은 상태로 돌아가야 하기 때문이다.
 */
@Service
public class EmailVerificationApiImpl implements EmailVerificationApi {

    private final EmailVerificationRepository verificationRepository;
    private final SchoolEmailDomainRepository schoolEmailDomainRepository;

    public EmailVerificationApiImpl(EmailVerificationRepository verificationRepository,
                                     SchoolEmailDomainRepository schoolEmailDomainRepository) {
        this.verificationRepository = verificationRepository;
        this.schoolEmailDomainRepository = schoolEmailDomainRepository;
    }

    @Override
    @Transactional
    public VerifiedEmail consume(String verificationToken, VerificationPurpose purpose) {
        EmailVerification verification = findProof(verificationToken)
                .orElseThrow(() -> new BusinessException(VerificationErrorCode.VERIFICATION_TOKEN_INVALID));
        Instant now = Instant.now();
        if (purpose == VerificationPurpose.STUDENT_REVERIFY || !verification.isTokenUsable(now, purpose)) {
            throw new BusinessException(VerificationErrorCode.VERIFICATION_TOKEN_INVALID);
        }

        String email = verification.getEmail();
        Long schoolId = schoolIdOf(email)
                // 코드를 보낼 땐 있었는데 그사이 학교 도메인이 내려간 경우. 가입을 진행할 근거가 없다.
                .orElseThrow(() -> new BusinessException(VerificationErrorCode.UNSUPPORTED_SCHOOL_DOMAIN));
        verification.consume(now);
        return new VerifiedEmail(email, schoolId, verification.getVerifiedAt());
    }

    @Override
    @Transactional
    public boolean tryConsumeStudentReverification(String token, String email, Long schoolId,
                                                   Instant termStartedAt, Instant now) {
        if (email == null || schoolId == null || termStartedAt == null || now == null) {
            return false;
        }
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        Optional<EmailVerification> matched = findProof(token)
                .filter(proof -> proof.isTokenUsable(now, VerificationPurpose.STUDENT_REVERIFY))
                .filter(proof -> normalizedEmail.equals(proof.getEmail()))
                .filter(proof -> isVerifiedInTerm(proof.getVerifiedAt(), termStartedAt, now))
                .filter(proof -> schoolIdOf(proof.getEmail()).filter(schoolId::equals).isPresent());
        matched.ifPresent(proof -> proof.consume(now));
        return matched.isPresent();
    }

    private Optional<EmailVerification> findProof(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return verificationRepository.findByTokenHash(VerificationHasher.sha256Hex(token));
    }

    private boolean isVerifiedInTerm(Instant verifiedAt, Instant termStartedAt, Instant now) {
        return verifiedAt != null && !verifiedAt.isBefore(termStartedAt) && !verifiedAt.isAfter(now);
    }

    private Optional<Long> schoolIdOf(String email) {
        int at = email.lastIndexOf('@');
        String domain = at < 0 ? "" : email.substring(at + 1);
        return schoolEmailDomainRepository.findByDomain(domain).map(SchoolEmailDomain::getSchoolId);
    }
}
