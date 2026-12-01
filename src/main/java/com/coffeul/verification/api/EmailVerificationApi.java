package com.coffeul.verification.api;

import java.time.Instant;

/**
 * 회원가입 · 비밀번호 재설정 · 재학생 재인증에서 인증 토큰을 소비하는 접점.
 * 토큰은 한 번만 쓸 수 있고(consumed_at), 용도가 다르면 통하지 않는다 (REQ-EV-005).
 */
public interface EmailVerificationApi {

    /**
     * 토큰을 소비하고 그 토큰에 묶인 이메일과 학교를 돌려준다.
     * 이메일을 요청 본문으로 받지 않고 여기서 꺼내는 이유는 다른 이메일로 바꿔치기하는 걸 막기 위해서다.
     *
     * @throws com.coffeul.common.error.BusinessException 만료 · 이미 사용 · 용도 불일치면 EV008
     */
    VerifiedEmail consume(String verificationToken, VerificationPurpose purpose);

    /** 같은 이메일·학교에서 이번 학기에 확인한 증명만 한 번 소비한다. 일치하지 않으면 소비하지 않는다. */
    boolean tryConsumeStudentReverification(String token, String email, Long schoolId, Instant termStartedAt, Instant now);

    record VerifiedEmail(String email, Long schoolId, Instant verifiedAt) {
    }
}
