package com.coffeul.menu.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.menu.domain.MenuItem;
import com.coffeul.menu.domain.OptionItem;
import com.coffeul.menu.infrastructure.MenuItemRepository;
import com.coffeul.menu.infrastructure.OptionItemRepository;
import com.coffeul.menu.presentation.StaffMenuResponse;
import com.coffeul.store.api.StoreBusinessHoursPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@Service
public class StaffMenuService {
    private final MenuItemRepository menus;
    private final OptionItemRepository options;
    private final StaffMenuAssembler assembler;
    private final StaffMenuAccess access;
    private final Clock clock;
    private final StoreBusinessHoursPort businessHours;
    private final ZoneId businessZone;

    public StaffMenuService(MenuItemRepository menus, OptionItemRepository options, StaffMenuAssembler assembler,
                            StaffMenuAccess access, ObjectProvider<Clock> clocks, StoreBusinessHoursPort businessHours,
                            @Value("${coffeul.business-zone:Asia/Seoul}") String businessZone) {
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.menus = menus;
        this.options = options;
        this.assembler = assembler;
        this.access = access;
        this.businessHours = businessHours;
        this.businessZone = ZoneId.of(businessZone);
    }

    @Transactional(readOnly = true)
    public List<StaffMenuResponse> listMenus(AuthUser staff, Long storeId) {
        requireAccess(staff, storeId);
        return assembler.assemble(menus.findNotDeletedByStoreId(storeId));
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
        access.requireAccess(staff, storeId);
    }
}
