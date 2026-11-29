package com.coffeul.member.api;

import java.util.Collection;
import java.util.Map;

/** 주문 관리 화면에서 고객 이름만 일괄 조회하는 포트. */
public interface MemberNameApi {

    Map<Long, String> findNamesByIds(Collection<Long> memberIds);
}
