package com.coffeul.member.infrastructure;

import com.coffeul.member.domain.Member;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface MemberRepository extends JpaRepository<Member, Long> {

    Optional<Member> findByEmail(String email);

    boolean existsByNickname(String nickname);

    /**
     * 현재 학기 시작 이전에 인증했거나 인증이 없는 활성 계정을 재인증 필요로 표시한다.
     * 앱 심사 계정은 로그인에서 학기 검사를 건너뛰므로(인증 시각이 있을 때) 표시하지 않는다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Member member set member.studentReverifyRequired = true "
            + "where member.status = 'ACTIVE' and member.studentReverifyRequired = false "
            + "and not (member.appReview = true and member.studentVerifiedAt is not null) "
            + "and (member.studentVerifiedAt is null or member.studentVerifiedAt < :termStart)")
    int markStudentReverifyRequired(@Param("termStart") Instant termStart);

    /** 현재 학기에 이미 인증했는데 표시가 남은 계정의 표시를 끈다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Member member set member.studentReverifyRequired = false "
            + "where member.studentReverifyRequired = true and member.studentVerifiedAt >= :termStart")
    int clearStudentReverifyRequired(@Param("termStart") Instant termStart);

    /**
     * 관리자 재인증 현황 목록. 탈퇴 계정과 앱 심사 계정(학기 검사를 건너뛴다)은 뺀다.
     * schoolId · reverifyRequired가 null이면 그 조건은 걸지 않는다.
     */
    @Query("select member from Member member where member.status = 'ACTIVE' "
            + "and not (member.appReview = true and member.studentVerifiedAt is not null) "
            + "and (:schoolId is null or member.schoolId = :schoolId) "
            + "and (:reverifyRequired is null or member.studentReverifyRequired = :reverifyRequired) "
            + "order by member.id")
    Slice<Member> findStudentReverifyList(@Param("schoolId") Long schoolId,
                                          @Param("reverifyRequired") Boolean reverifyRequired,
                                          Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select member from Member member where member.id = :id")
    Optional<Member> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select member from Member member where member.email = :email")
    Optional<Member> findByEmailForUpdate(@Param("email") String email);
}
