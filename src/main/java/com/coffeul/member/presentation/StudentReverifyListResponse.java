package com.coffeul.member.presentation;

import java.time.OffsetDateTime;
import java.util.List;

/** 관리자 웹 재학생 재인증 현황 응답 data. 이메일은 가려서 내려보낸다. */
public record StudentReverifyListResponse(List<Item> content, int page, int size, boolean hasNext) {

    public record Item(Long memberId, Long schoolId, String emailMasked, String nickname,
                        OffsetDateTime studentVerifiedAt, boolean reverifyRequired) {
    }
}
