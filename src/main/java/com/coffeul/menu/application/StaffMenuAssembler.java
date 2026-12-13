package com.coffeul.menu.application;

import com.coffeul.menu.domain.MenuItem;
import com.coffeul.menu.domain.MenuItemCategoryLink;
import com.coffeul.menu.infrastructure.MenuItemCategoryLinkRepository;
import com.coffeul.menu.presentation.StaffMenuResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 점주 메뉴 응답(MS-12 목록 · 생성 · 수정 · 복구)을 한 모양으로 만든다. */
@Component
class StaffMenuAssembler {
    private final MenuOptionReader optionReader;
    private final MenuItemCategoryLinkRepository categoryLinks;
    private final Clock clock;
    private final String cdnBaseUrl;

    StaffMenuAssembler(MenuOptionReader optionReader, MenuItemCategoryLinkRepository categoryLinks,
                       ObjectProvider<Clock> clocks, @Value("${coffeul.cdn.base-url:}") String cdnBaseUrl) {
        this.optionReader = optionReader;
        this.categoryLinks = categoryLinks;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.cdnBaseUrl = cdnBaseUrl;
    }

    StaffMenuResponse assemble(MenuItem menu) {
        return assemble(List.of(menu)).get(0);
    }

    /** 입력 순서를 지킨다. 그룹 · 옵션 · 분류는 메뉴 목록 전체에 한 번씩만 조회한다. */
    List<StaffMenuResponse> assemble(List<MenuItem> items) {
        if (items.isEmpty()) {
            return List.of();
        }
        List<Long> ids = items.stream().map(MenuItem::getId).toList();
        var groupsByMenu = optionReader.findGroupsByMenuIds(ids);
        Map<Long, List<Long>> categoriesByMenu = categoryLinks.findByMenuItemIds(ids).stream()
                .collect(Collectors.groupingBy(MenuItemCategoryLink::getMenuItemId,
                        Collectors.mapping(MenuItemCategoryLink::getCategoryId, Collectors.toList())));
        Instant now = clock.instant();
        return items.stream().map(menu -> new StaffMenuResponse(menu.getId(), menu.getName(), menu.getStatus(),
                menu.isSoldOut(now),
                groupsByMenu.getOrDefault(menu.getId(), List.of()).stream()
                        .map(entry -> new StaffMenuResponse.OptionGroup(entry.group().getId(), entry.group().getName(),
                                entry.options().stream().map(option -> new StaffMenuResponse.Option(option.getId(),
                                        option.getName(), option.isSoldOut(now), option.getPriceDelta())).toList(),
                                entry.group().isRequired(), entry.group().getMaxSelect()))
                        .toList(),
                menu.getBasePrice(), menu.getDescription(), blankToNull(menu.getImageKey()), imageUrlOf(menu),
                categoriesByMenu.getOrDefault(menu.getId(), List.of()))).toList();
    }

    private String imageUrlOf(MenuItem menu) {
        String key = blankToNull(menu.getImageKey());
        return key == null ? null : cdnBaseUrl + "/" + key;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
