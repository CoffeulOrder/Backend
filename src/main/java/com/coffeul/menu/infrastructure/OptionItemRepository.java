package com.coffeul.menu.infrastructure;

import com.coffeul.menu.domain.OptionItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OptionItemRepository extends JpaRepository<OptionItem, Long> {

    List<OptionItem> findByOptionGroupIdInOrderBySortOrder(List<Long> optionGroupIds);

    /** 제거되지 않은 옵션만. */
    @Query("select o from OptionItem o where o.optionGroupId in :groupIds and o.deletedAt is null "
            + "order by o.sortOrder asc, o.id asc")
    List<OptionItem> findActiveByOptionGroupIds(@Param("groupIds") List<Long> groupIds);

    /** 제거된 옵션까지 포함한다. 같은 이름을 되살릴 때 쓰며, 그룹과 같은 이유로 잠금 읽기다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OptionItem o where o.optionGroupId in :groupIds order by o.sortOrder asc, o.id asc")
    List<OptionItem> findAllByOptionGroupIds(@Param("groupIds") List<Long> groupIds);

    /** 삭제된 메뉴 · 제거된 그룹 · 제거된 옵션은 품절 변경 대상이 아니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select option from OptionItem option join OptionGroup optionGroup on option.optionGroupId = optionGroup.id "
            + "join MenuItem menu on optionGroup.menuItemId = menu.id "
            + "where menu.storeId = :storeId and option.id = :optionItemId and menu.status <> 'DELETED' "
            + "and optionGroup.deletedAt is null and option.deletedAt is null")
    Optional<OptionItem> findForUpdate(@Param("storeId") Long storeId, @Param("optionItemId") Long optionItemId);
}
