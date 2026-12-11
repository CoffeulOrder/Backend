package com.coffeul.menu.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.menu.domain.MenuItem;
import com.coffeul.menu.domain.OptionItem;
import com.coffeul.menu.infrastructure.MenuItemRepository;
import com.coffeul.menu.infrastructure.OptionItemRepository;
import com.coffeul.menu.presentation.StaffMenuResponse;
import com.coffeul.store.api.StoreAccessPolicy;
import com.coffeul.store.api.StoreBusinessHoursPort;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StoreQueryApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

@Service
public class StaffMenuService {
    private final MenuItemRepository menus;
    private final OptionItemRepository options;
    private final MenuOptionReader optionReader;
    private final StaffCredentialPort staffAccounts;
    private final StoreQueryApi stores;
    private final StoreAccessPolicy access;
    private final Clock clock;
    private final StoreBusinessHoursPort businessHours;
    private final ZoneId businessZone;

    public StaffMenuService(MenuItemRepository menus, OptionItemRepository options, MenuOptionReader optionReader,
                            StaffCredentialPort staffAccounts, StoreQueryApi stores, StoreAccessPolicy access,
                            ObjectProvider<Clock> clocks, StoreBusinessHoursPort businessHours,
                            @Value("${coffeul.business-zone:Asia/Seoul}") String businessZone) {
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.menus = menus;
        this.options = options;
        this.optionReader = optionReader;
        this.staffAccounts = staffAccounts;
        this.stores = stores;
        this.access = access;
        this.businessHours = businessHours;
        this.businessZone = ZoneId.of(businessZone);
    }

    @Transactional(readOnly = true)
    public List<StaffMenuResponse> listMenus(AuthUser staff, Long storeId) {
        requireAccess(staff, storeId);
        List<MenuItem> items = menus.findByStoreIdOrderBySortOrderAscIdAsc(storeId);
        var groupsByMenu = optionReader.findGroupsByMenuIds(items.stream().map(MenuItem::getId).toList());
        Instant now = clock.instant();
        return items.stream().map(menu -> new StaffMenuResponse(menu.getId(), menu.getName(), menu.getStatus(),
                menu.isSoldOut(now), groupsByMenu.getOrDefault(menu.getId(), List.of()).stream()
                .map(entry -> new StaffMenuResponse.OptionGroup(entry.group().getId(), entry.group().getName(),
                        entry.options().stream().map(option -> new StaffMenuResponse.Option(option.getId(),
                                option.getName(), option.isSoldOut(now))).toList()))
                .toList())).toList();
    }

    @Transactional
    public MenuItem changeMenuSoldOut(AuthUser staff, Long storeId, Long menuId, boolean soldOut) {
        requireAccess(staff, storeId);
        MenuItem menu = menus.findForUpdate(storeId, menuId)
                .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        menu.changeSoldOut(soldOut, soldOut ? soldOutUntil(storeId) : null);
        return menu;
    }

    @Transactional
    public OptionItem changeOptionSoldOut(AuthUser staff, Long storeId, Long optionItemId, boolean soldOut) {
        requireAccess(staff, storeId);
        OptionItem option = options.findForUpdate(storeId, optionItemId)
                .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        option.changeSoldOut(soldOut, soldOut ? soldOutUntil(storeId) : null);
        return option;
    }

    private Instant soldOutUntil(Long storeId) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), businessZone);
        return businessHours.findNextOpening(storeId, today)
                .map(opening -> opening.atZone(businessZone).toInstant())
                .orElse(null);
    }

    private void requireAccess(AuthUser staff, Long storeId) {
        if (staff.type() != AuthUser.SubjectType.STAFF
                || (staff.role() != AuthUser.Role.OWNER && staff.role() != AuthUser.Role.STAFF)) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        staffAccounts.findById(staff.id())
                .filter(account -> account.active() && account.role().equals(staff.role().name())
                        && Objects.equals(account.merchantId(), staff.merchantId()))
                .orElseThrow(() -> new BusinessException(StoreErrorCode.FORBIDDEN));
        if (stores.findById(storeId).isEmpty()) {
            throw new BusinessException(StoreErrorCode.NOT_FOUND);
        }
        access.check(staff, storeId);
    }
}
