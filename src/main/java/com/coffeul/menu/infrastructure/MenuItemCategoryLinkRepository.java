package com.coffeul.menu.infrastructure;

import com.coffeul.menu.domain.MenuItemCategoryLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface MenuItemCategoryLinkRepository extends JpaRepository<MenuItemCategoryLink, MenuItemCategoryLink.Id> {

    @Query("select l from MenuItemCategoryLink l where l.id.menuItemId in :menuItemIds "
            + "order by l.sortOrder asc, l.id.categoryId asc")
    List<MenuItemCategoryLink> findByMenuItemIds(@Param("menuItemIds") Collection<Long> menuItemIds);
}
