package com.coffeul.menu.application;

import com.coffeul.menu.api.MenuItemView;
import com.coffeul.menu.api.MenuQueryApi;
import com.coffeul.menu.domain.MenuItem;
import com.coffeul.menu.infrastructure.MenuItemRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Component
public class MenuQueryApiImpl implements MenuQueryApi {

    private final MenuItemRepository menuItemRepository;
    private final MenuOptionReader menuOptionReader;
    private final Clock clock;

    public MenuQueryApiImpl(MenuItemRepository menuItemRepository,
                            MenuOptionReader menuOptionReader,
                            ObjectProvider<Clock> clocks) {
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.menuItemRepository = menuItemRepository;
        this.menuOptionReader = menuOptionReader;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<MenuItemView> findMenuItem(Long storeId, Long menuId) {
        return menuItemRepository.findById(menuId)
                .filter(item -> item.getStoreId().equals(storeId) && "ACTIVE".equals(item.getStatus()))
                .map(this::toView);
    }

    private MenuItemView toView(MenuItem item) {
        Instant now = clock.instant();
        List<MenuItemView.OptionGroupView> groupViews = menuOptionReader.findGroups(item.getId()).stream()
                .map(entry -> {
                    var group = entry.group();
                    return new MenuItemView.OptionGroupView(
                            group.getId(), group.getName(), group.isRequired(), group.getMinSelect(), group.getMaxSelect(),
                            entry.options().stream()
                                    .map(option -> new MenuItemView.OptionItemView(
                                            option.getId(), option.getOptionGroupId(), option.getName(),
                                            option.getPriceDelta(), option.isSoldOut(now)))
                                    .toList());
                })
                .toList();

        return new MenuItemView(item.getId(), item.getStoreId(), item.getName(), item.getBasePrice(),
                item.isSoldOut(now), groupViews);
    }
}
