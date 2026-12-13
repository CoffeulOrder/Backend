package com.coffeul.menu.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse.FieldError;
import com.coffeul.menu.api.MenuErrorCode;
import com.coffeul.menu.domain.OptionGroup;
import com.coffeul.menu.domain.OptionItem;
import com.coffeul.menu.infrastructure.OptionGroupRepository;
import com.coffeul.menu.infrastructure.OptionItemRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.coffeul.menu.application.MenuWriteValidator.key;

/**
 * 메뉴의 옵션 그룹 · 옵션을 점주가 보낸 정의에 맞춘다. 호출하는 쪽이 그 메뉴 행을 잠근 상태여야 한다.
 * <ul>
 *   <li>이름이 같은 그룹 · 옵션은 행을 그대로 두고 값만 바꾼다 — 옵션 번호, 품절 상태, 주문 기록의 참조가 유지된다.</li>
 *   <li>요청에 없는 그룹 · 옵션은 지우지 않고 제거 표시(deleted_at)만 한다. 주문 항목이 FK로 참조하기 때문이다.</li>
 *   <li>제거된 것과 같은 이름이 다시 오면 새 행을 만들지 않고 되살린다(이름 유니크 키 유지).</li>
 * </ul>
 */
@Component
class MenuOptionEditor {
    private final OptionGroupRepository groups;
    private final OptionItemRepository items;
    private final Clock clock;

    MenuOptionEditor(OptionGroupRepository groups, OptionItemRepository items, ObjectProvider<Clock> clocks) {
        this.groups = groups;
        this.items = items;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    /** 메뉴의 옵션 그룹을 요청 목록(순서 포함)과 똑같이 맞춘다. */
    void replaceGroups(Long menuId, List<MenuDrafts.Group> requested) {
        Instant now = clock.instant();
        Map<String, OptionGroup> existing = existingByName(menuId);
        Map<Long, List<OptionItem>> itemsByGroup = itemsOf(existing.values());
        int order = 0;
        for (MenuDrafts.Group draft : requested) {
            upsert(menuId, existing.remove(key(draft.name())), draft, order++, itemsByGroup, now);
        }
        for (OptionGroup leftover : existing.values()) {
            if (!leftover.isRetired()) {
                leftover.retire(now);
                itemsByGroup.getOrDefault(leftover.getId(), List.of()).forEach(item -> item.retire(now));
            }
        }
    }

    /** 새 그룹을 메뉴의 맨 끝에 붙인다. 같은 이름의 사용 중인 그룹이 있으면 거절한다. @return 그룹 번호 */
    Long addGroup(Long menuId, MenuDrafts.Group draft) {
        Instant now = clock.instant();
        Map<String, OptionGroup> existing = existingByName(menuId);
        OptionGroup same = existing.get(key(draft.name()));
        if (same != null && !same.isRetired()) {
            throw new BusinessException(MenuErrorCode.DUPLICATE_NAME, "같은 이름의 옵션 그룹이 이미 있어요: " + draft.name());
        }
        List<OptionGroup> active = existing.values().stream().filter(group -> !group.isRetired()).toList();
        if (active.size() + 1 > MenuWriteValidator.GROUPS_MAX) {
            // PUT의 전체 교체와 같은 한도. 넘는 메뉴가 생기면 앱이 그 메뉴를 다시 저장하지 못한다.
            String reason = "옵션 그룹은 메뉴마다 " + MenuWriteValidator.GROUPS_MAX + "개까지 둘 수 있어요. (메뉴 번호 " + menuId + ")";
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, reason,
                    List.of(new FieldError("menuIds", reason)));
        }
        int order = active.stream().mapToInt(OptionGroup::getSortOrder).max().orElse(-1) + 1;
        return upsert(menuId, same, draft, order, itemsOf(existing.values()), now).getId();
    }

    private OptionGroup upsert(Long menuId, OptionGroup existing, MenuDrafts.Group draft, int sortOrder,
                               Map<Long, List<OptionItem>> itemsByGroup, Instant now) {
        int optionCount = draft.options().size();
        OptionGroup group;
        if (existing == null) {
            int maxSelect = draft.maxSelect() != null ? draft.maxSelect() : 1;
            group = groups.save(OptionGroup.create(menuId, draft.name(), optionTypeOf(draft.name()),
                    draft.required(), maxSelect, sortOrder));
        } else {
            // 기존 최대 선택 수는 옵션이 줄어도 옵션 수를 넘지 않게 맞춘다.
            int maxSelect = draft.maxSelect() != null ? draft.maxSelect()
                    : Math.max(1, Math.min(existing.getMaxSelect(), optionCount));
            existing.revive();
            existing.change(draft.required(), maxSelect, sortOrder);
            group = existing;
        }
        Map<String, OptionItem> existingItems = new LinkedHashMap<>();
        itemsByGroup.getOrDefault(group.getId(), List.of()).forEach(item -> existingItems.put(key(item.getName()), item));
        int order = 0;
        for (MenuDrafts.Option option : draft.options()) {
            OptionItem item = existingItems.remove(key(option.name()));
            if (item == null) {
                items.save(OptionItem.create(group.getId(), option.name(), option.priceDelta(), order));
            } else {
                item.revive();
                item.change(option.priceDelta(), order);
            }
            order++;
        }
        existingItems.values().forEach(item -> item.retire(now));
        return group;
    }

    /** 제거된 그룹까지 이름(대소문자 무시)으로 모은다. DB 유니크 키가 같은 기준이다. */
    private Map<String, OptionGroup> existingByName(Long menuId) {
        Map<String, OptionGroup> byName = new LinkedHashMap<>();
        for (OptionGroup group : groups.findAllByMenuItemId(menuId)) {
            byName.put(key(group.getName()), group);
        }
        return byName;
    }

    private Map<Long, List<OptionItem>> itemsOf(Iterable<OptionGroup> existing) {
        List<Long> ids = new ArrayList<>();
        existing.forEach(group -> ids.add(group.getId()));
        if (ids.isEmpty()) {
            return new HashMap<>();
        }
        return items.findAllByOptionGroupIds(ids).stream()
                .collect(Collectors.groupingBy(OptionItem::getOptionGroupId, HashMap::new, Collectors.toList()));
    }

    /** 앱은 그룹 종류를 보내지 않는다. 온도 · 사이즈는 기존 시드와 같은 종류로 두고 나머지는 EXTRA다. */
    static String optionTypeOf(String groupName) {
        return switch (groupName) {
            case "온도" -> "TEMPERATURE";
            case "사이즈" -> "SIZE";
            default -> "EXTRA";
        };
    }
}
