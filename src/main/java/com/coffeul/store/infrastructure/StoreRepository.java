package com.coffeul.store.infrastructure;

import com.coffeul.store.domain.Store;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface StoreRepository extends JpaRepository<Store, Long> {

    List<Store> findByMerchantId(Long merchantId);

    List<Store> findBySchoolIdAndAppReview(Long schoolId, boolean appReview);

    boolean existsByIdAndAppReviewTrue(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Store s where s.id = :id")
    Optional<Store> findByIdForUpdate(@Param("id") Long id);

    /**
     * 영업 상태만 공유 잠금(FOR SHARE)으로 읽는다. 엔티티가 아니라 값이라 영속성 컨텍스트에 이미 있는 낡은 매장을
     * 돌려주지 않고, 읽은 트랜잭션이 끝날 때까지 상태 변경(UPDATE)이 기다린다.
     */
    @Query(value = "select status from store where id = :id for share", nativeQuery = true)
    Optional<String> findStatusForShare(@Param("id") Long id);
}
