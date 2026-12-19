package com.coffeul.member.api;

/** 회원 탈퇴 트랜잭션에서 고객의 기기 알림 등록을 해제한다. */
public record MemberWithdrawnEvent(long memberId) {
}
