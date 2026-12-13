package com.coffeul.member.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.member.domain.Member;
import com.coffeul.member.infrastructure.MemberRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * 관리자 웹의 재학생 재인증 현황 조회. 표시는 학기 경계 스케줄러가 맞춘 저장값을 그대로 읽는다.
 * 토큰이 아직 살아 있어도 운영자 계정이 지금 ACTIVE인지 DB에서 다시 확인한다 (REQ-AUTH-012 방식).
 */
@Service
public class StudentReverifyAdminQueryService {

    /** 조회할 재인증 상태. REQUIRED는 재인증이 필요한 계정, VERIFIED는 이번 학기 인증을 마친 계정. */
    public enum Filter {
        ALL(null), REQUIRED(true), VERIFIED(false);

        private final Boolean reverifyRequired;

        Filter(Boolean reverifyRequired) {
            this.reverifyRequired = reverifyRequired;
        }
    }

    public record Page(List<Member> content, int page, int size, boolean hasNext) {
    }

    private final MemberRepository members;
    private final StaffCredentialPort staffCredentials;

    public StudentReverifyAdminQueryService(MemberRepository members, StaffCredentialPort staffCredentials) {
        this.members = members;
        this.staffCredentials = staffCredentials;
    }

    @Transactional(readOnly = true)
    public Page list(AuthUser authUser, Filter filter, Long schoolId, int page, int size) {
        requireActiveAdmin(authUser);
        Objects.requireNonNull(filter, "filter");
        Slice<Member> slice = members.findStudentReverifyList(schoolId, filter.reverifyRequired, PageRequest.of(page, size));
        return new Page(slice.getContent(), page, size, slice.hasNext());
    }

    private void requireActiveAdmin(AuthUser authUser) {
        if (authUser.type() != AuthUser.SubjectType.STAFF || authUser.role() != AuthUser.Role.ADMIN) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        boolean activeAdmin = staffCredentials.findById(authUser.id())
                .map(staff -> staff.active() && "ADMIN".equals(staff.role()))
                .orElse(false);
        if (!activeAdmin) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
    }
}
