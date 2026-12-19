package com.coffeul.menu.infrastructure;

import com.coffeul.menu.domain.OptionGroup;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface OptionGroupRepository extends JpaRepository<OptionGroup, Long> {

    List<OptionGroup> findByMenuItemIdOrderBySortOrder(Long menuItemId);

    /** 제거되지 않은 그룹만. 고객 조회 · 주문 검증 · 점주 목록이 읽는다. */
    @Query("select g from OptionGroup g where g.menuItemId in :menuItemIds and g.deletedAt is null "
            + "order by g.sortOrder asc, g.id asc")
    List<OptionGroup> findActiveByMenuItemIds(@Param("menuItemIds") List<Long> menuItemIds);

    /**
     * 제거된 그룹까지 포함한다. 같은 이름을 되살릴 때 쓰고, 편집기가 메뉴 행을 잠근 뒤에 읽는다.
     * 잠금 읽기라서 메뉴 락을 기다리는 사이 다른 요청이 커밋한 그룹도 본다 — 일반 읽기는 트랜잭션의 첫 읽기 시점
     * 스냅샷(REPEATABLE READ)이라 그걸 못 본다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from OptionGroup g where g.menuItemId = :menuItemId order by g.sortOrder asc, g.id asc")
    List<OptionGroup> findAllByMenuItemId(@Param("menuItemId") Long menuItemId);
}
