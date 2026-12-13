package com.coffeul.member.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.member.application.StudentReverifyAdminQueryService;
import com.coffeul.member.application.StudentReverifyAdminQueryService.Filter;
import com.coffeul.member.domain.Member;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** 관리자 웹: 학기 경계 재학생 재인증 현황(재인증 필요 / 완료) 조회. ADMIN 전용. */
@RestController
public class AdminStudentReverifyController {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;
    private static final ZoneOffset KST = ZoneOffset.of("+09:00");

    private final StudentReverifyAdminQueryService queryService;

    public AdminStudentReverifyController(StudentReverifyAdminQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/api/v1/admin/members/student-reverification")
    public ApiResponse<StudentReverifyListResponse> list(AuthUser authUser,
                                                          @RequestParam(required = false) String status,
                                                          @RequestParam(required = false) Long schoolId,
                                                          @RequestParam(defaultValue = "0") int page,
                                                          @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {
        Filter filter = parseFilter(status);
        validatePaging(page, size);

        StudentReverifyAdminQueryService.Page result = queryService.list(authUser, filter, schoolId, page, size);
        List<StudentReverifyListResponse.Item> content = result.content().stream().map(this::toItem).toList();
        return ApiResponse.success("재학생 재인증 현황을 불러왔어요.",
                new StudentReverifyListResponse(content, result.page(), result.size(), result.hasNext()));
    }

    private StudentReverifyListResponse.Item toItem(Member member) {
        return new StudentReverifyListResponse.Item(member.getId(), member.getSchoolId(), maskEmail(member.getEmail()),
                member.getNickname(), toKst(member.getStudentVerifiedAt()), member.isStudentReverifyRequired());
    }

    /** 앞 두 글자만 남기고 가린다 (두 글자 이하면 첫 글자만). 학교 도메인은 운영자가 학교를 가려내도록 둔다. */
    static String maskEmail(String email) {
        if (email == null) {
            return null;
        }
        int at = email.indexOf('@');
        if (at < 1) {
            return "***";
        }
        int keep = Math.min(2, Math.max(1, at - 1));
        return email.substring(0, keep) + "***" + email.substring(at);
    }

    private Filter parseFilter(String status) {
        if (status == null) {
            return Filter.ALL;
        }
        try {
            return Filter.valueOf(status);
        } catch (IllegalArgumentException ex) {
            throw invalid("status", "status는 ALL, REQUIRED, VERIFIED 중 하나로 입력해 주세요.");
        }
    }

    private void validatePaging(int page, int size) {
        if (page < 0) {
            throw invalid("page", "page는 0 이상이에요.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw invalid("size", "size는 1 이상 " + MAX_PAGE_SIZE + " 이하예요.");
        }
    }

    private BusinessException invalid(String field, String reason) {
        return new BusinessException(CommonErrorCode.VALIDATION_FAILED, reason,
                List.of(new ApiResponse.FieldError(field, reason)));
    }

    private OffsetDateTime toKst(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, KST);
    }
}
