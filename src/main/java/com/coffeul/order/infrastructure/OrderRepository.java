package com.coffeul.order.infrastructure;

import com.coffeul.order.domain.Order;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Long> {

    Optional<Order> findByMemberIdAndIdempotencyKey(Long memberId, String idempotencyKey);

    interface PaymentConfirmationState {
        String getStatus();

        Instant getExpiresAt();
    }

    Optional<PaymentConfirmationState> findPaymentConfirmationStateByIdAndMemberId(Long id, Long memberId);

    long countByMemberIdAndStatusNotIn(Long memberId, Collection<String> excludedStatuses);

    long countByStoreIdAndStatusIn(Long storeId, Collection<String> includedStatuses);

    /**
     * 상태 전이(MS-22~26 · 결제 대기 만료 작업) 전용 조회. 같은 주문에 동시에 들어온 요청을
     * {@code SELECT ... FOR UPDATE}로 한 줄로 세운다 — 뒤에 걸린 요청은 앞선 트랜잭션이 커밋할 때까지
     * 블로킹된 뒤 "그새 바뀐" 최신 상태를 그대로 읽으므로, rules.py의 조건부 UPDATE(WHERE status = :from)와
     * 같은 보장("동시에 다른 전이 → 한쪽만 성공")을 낙관적 재시도 없이 얻는다. 태블릿 두 대가 거의 동시에
     * 버튼을 누르는 정도의 동시성이라 행 잠금 대기가 문제되지 않는다 (JOB_RULES: 서버 1대 가정).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") Long id);

    interface ReviewCandidate {
        Long getId();

        Instant getAppReviewNextAt();
    }

    @Query("""
            SELECT o.id AS id, o.appReviewNextAt AS appReviewNextAt FROM Order o
            WHERE o.appReview = true AND o.appReviewNextAt <= :now
                AND o.status IN ('REQUESTED', 'ACCEPTED', 'MAKING', 'READY')
                AND (:afterTime IS NULL OR o.appReviewNextAt > :afterTime
                    OR (o.appReviewNextAt = :afterTime AND o.id > :afterId))
            ORDER BY o.appReviewNextAt, o.id
            """)
    List<ReviewCandidate> findDueAppReviewOrders(@Param("now") Instant now, @Param("afterTime") Instant afterTime,
                                                @Param("afterId") Long afterId, Pageable pageable);

    List<Order> findTop100ByStatusAndExpiresAtLessThan(String status, Instant threshold);

    interface RequestTimeoutCandidate {
        Long getId();

        Instant getRequestDeadlineAt();
    }

    /** 건별 실패가 첫 페이지를 계속 점유하지 않도록 마감 기한·ID로 다음 배치를 찾는다. */
    @Query("""
            SELECT o.id AS id, o.requestDeadlineAt AS requestDeadlineAt FROM Order o
            WHERE o.status = 'REQUESTED' AND o.requestDeadlineAt <= :now
                AND (:afterDeadline IS NULL OR o.requestDeadlineAt > :afterDeadline
                    OR (o.requestDeadlineAt = :afterDeadline AND o.id > :afterId))
            ORDER BY o.requestDeadlineAt ASC, o.id ASC
            """)
    List<RequestTimeoutCandidate> findRequestTimeoutCandidates(@Param("now") Instant now,
            @Param("afterDeadline") Instant afterDeadline, @Param("afterId") Long afterId, Pageable pageable);

    /** MS-20: 접수 ~ 픽업 대기 주문을 접수순으로. */
    List<Order> findByStoreIdAndStatusInOrderByPlacedAtAsc(Long storeId, Collection<String> statuses);

    /** MS-21: 영업일 하루치 전체 주문. */
    List<Order> findByStoreIdAndBusinessDate(Long storeId, LocalDate businessDate);

    /**
     * MS-17: 내 주문 목록. 만료된 결제 대기는 뺀다. idx_orders_member_created를 타도록 정렬은 호출하는 쪽이
     * (created_at DESC, id DESC)로 넘긴다. Slice라 count 쿼리 없이 hasNext만 알 수 있다.
     */
    Slice<Order> findByMemberIdAndStatusNot(Long memberId, String excludedStatus, Pageable pageable);

    Slice<Order> findByMemberIdAndStatusIn(Long memberId, Collection<String> statuses, Pageable pageable);

    /** MS-18 aheadCount: 같은 매장에서 나보다 먼저 접수된(placed_at이 이른) 대기 주문 수. */
    long countByStoreIdAndStatusInAndPlacedAtLessThan(Long storeId, Collection<String> statuses, Instant placedAt);
}
