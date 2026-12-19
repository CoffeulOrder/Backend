package com.coffeul.member.api;

/** 다른 모듈이 회원이 있고 이용 가능한 상태인지만 확인할 때 쓰는 포트. */
public interface MemberStatusApi {

    boolean isActive(Long memberId);

    /** 등록과 탈퇴가 같은 회원에 대해 동시에 처리되지 않도록 현재 트랜잭션에서 잠근다. */
    boolean isActiveForUpdate(Long memberId);
}
