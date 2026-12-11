package com.coffeul.auth.api;

/**
 * 인증된 요청의 주체 (rules.py AUTH_SPEC).
 * 토큰 파싱은 인증 모듈에서 하고, 다른 모듈에는 인증 주체 정보를 전달한다.
 */
public record AuthUser(Long id, SubjectType type, Role role, Long schoolId, Long merchantId, boolean appReview) {

    public AuthUser(Long id, SubjectType type, Role role, Long schoolId, Long merchantId) {
        this(id, type, role, schoolId, merchantId, false);
    }

    public enum SubjectType {
        MEMBER, STAFF
    }

    public enum Role {
        CUSTOMER, STAFF, OWNER, ADMIN
    }
}
