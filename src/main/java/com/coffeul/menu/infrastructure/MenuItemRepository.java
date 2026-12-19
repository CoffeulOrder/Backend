package com.coffeul.menu.infrastructure;

import com.coffeul.menu.domain.MenuItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MenuItemRepository extends JpaRepository<MenuItem, Long> {

    List<MenuItem> findByStoreIdOrderBySortOrder(Long storeId);

    List<MenuItem> findByStoreIdOrderBySortOrderAscIdAsc(Long storeId);

    /** 점주 목록용: 삭제된 메뉴는 빼고 숨김 메뉴는 넣는다. */
    @Query("select menu from MenuItem menu where menu.storeId = :storeId and menu.status <> 'DELETED' "
            + "order by menu.sortOrder asc, menu.id asc")
    List<MenuItem> findNotDeletedByStoreId(@Param("storeId") Long storeId);

    /** 삭제되지 않은 메뉴만 잠근다. 삭제된 메뉴는 품절·수정 대상이 아니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select menu from MenuItem menu where menu.storeId = :storeId and menu.id = :menuId "
            + "and menu.status <> 'DELETED'")
    Optional<MenuItem> findForUpdate(@Param("storeId") Long storeId, @Param("menuId") Long menuId);

    /** 복구용: 삭제된 메뉴까지 포함해 잠근다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select menu from MenuItem menu where menu.storeId = :storeId and menu.id = :menuId")
    Optional<MenuItem> findAnyForUpdate(@Param("storeId") Long storeId, @Param("menuId") Long menuId);

    /** 같은 매장에서 이 이름을 쓰는 삭제되지 않은 메뉴(숨김 포함). DB 콜레이션(ai_ci)대로 비교한다. */
    @Query("select menu from MenuItem menu where menu.storeId = :storeId and menu.name = :name "
            + "and menu.status <> 'DELETED'")
    List<MenuItem> findNotDeletedByName(@Param("storeId") Long storeId, @Param("name") String name);

    @Query("select coalesce(max(menu.sortOrder), 0) from MenuItem menu where menu.storeId = :storeId")
    int findMaxSortOrder(@Param("storeId") Long storeId);

    @Query("select mi from MenuItem mi join MenuItemCategoryLink l on l.id.menuItemId = mi.id "
            + "where mi.storeId = :storeId and l.id.categoryId = :categoryId order by mi.sortOrder")
    List<MenuItem> findByStoreIdAndCategoryId(@Param("storeId") Long storeId, @Param("categoryId") Long categoryId);
}
