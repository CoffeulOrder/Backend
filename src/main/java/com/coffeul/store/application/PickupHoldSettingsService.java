package com.coffeul.store.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.store.api.PickupHoldPolicy;
import com.coffeul.store.api.StoreAccessPolicy;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.domain.Store;
import com.coffeul.store.domain.StoreBusinessHour;
import com.coffeul.store.domain.StoreBusinessHourId;
import com.coffeul.store.infrastructure.StoreBusinessHourRepository;
import com.coffeul.store.infrastructure.StoreRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@Service
public class PickupHoldSettingsService implements PickupHoldPolicy {

    private static final int MIN_HOLD_MINUTES = 5;

    private final StoreRepository stores;
    private final StoreBusinessHourRepository hours;
    private final StaffCredentialPort staffAccounts;
    private final StoreAccessPolicy access;
    private final ZoneId businessZone;

    public PickupHoldSettingsService(StoreRepository stores, StoreBusinessHourRepository hours,
                                     StaffCredentialPort staffAccounts, StoreAccessPolicy access,
                                     @Value("${coffeul.business-zone:Asia/Seoul}") String businessZone) {
        this.stores = stores;
        this.hours = hours;
        this.staffAccounts = staffAccounts;
        this.access = access;
        this.businessZone = ZoneId.of(businessZone);
    }

    public record Day(int dayOfWeek, LocalTime openTime, LocalTime closeTime, LocalTime lastOrderTime, boolean closed) {
    }

    public record Settings(int holdMinutes, int minHoldMinutes, Integer maxHoldMinutes, List<Day> days) {
    }

    @Transactional(readOnly = true)
    public Settings get(AuthUser staff, Long storeId) {
        requireStaff(staff, false);
        checkCurrentAccount(staff, storeId);
        return settings(findStore(storeId), loadDays(storeId));
    }

    @Transactional
    public Settings update(AuthUser staff, Long storeId, int holdMinutes, List<Day> days) {
        requireStaff(staff, true);
        Store store = stores.findByIdForUpdate(storeId).orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
        checkCurrentAccount(staff, storeId);

        Map<Integer, Day> byDay = days.stream().collect(Collectors.toMap(Day::dayOfWeek, Function.identity(),
                (first, duplicate) -> { throw invalid("요일별 운영 시간을 한 번씩 입력해 주세요."); }));
        if (byDay.size() != 7 || !byDay.keySet().stream().allMatch(day -> day >= 1 && day <= 7)) {
            throw invalid("월요일부터 일요일까지 운영 시간을 입력해 주세요.");
        }
        List<Day> normalized = IntStream.rangeClosed(1, 7).mapToObj(byDay::get).map(this::validateDay).toList();
        Integer max = maxHoldMinutes(normalized);
        if (max == null || holdMinutes < MIN_HOLD_MINUTES || holdMinutes > max) {
            throw invalid("보관 시간은 최소 5분이며 모든 영업일의 마감과 라스트오더 차이 이하여야 해요.");
        }

        Map<Integer, StoreBusinessHour> existing = existingHours(storeId);
        for (Day day : normalized) {
            StoreBusinessHour hour = existing.get(day.dayOfWeek());
            if (hour == null) {
                hour = new StoreBusinessHour(storeId, day.dayOfWeek());
            }
            hour.changeHours(day.openTime(), day.closeTime(), day.lastOrderTime(), day.closed());
            hours.save(hour);
        }
        store.changePickupHoldMinutes(holdMinutes);
        return new Settings(holdMinutes, MIN_HOLD_MINUTES, max, normalized);
    }

    @Override
    @Transactional(readOnly = true)
    public Instant cleanupAvailableAt(Long storeId, LocalDate businessDate, Instant readyAt) {
        Store store = findStore(storeId);
        Instant deadline = readyAt.plus(store.getPickupHoldMinutes(), ChronoUnit.MINUTES);
        LocalDate date = businessDate == null ? readyAt.atZone(businessZone).toLocalDate() : businessDate;
        return hours.findById(new StoreBusinessHourId(storeId, date.getDayOfWeek().getValue()))
                .filter(hour -> !hour.isClosed() && hour.getCloseTime() != null)
                .map(hour -> date.atTime(hour.getCloseTime()).atZone(businessZone).toInstant())
                .filter(closing -> closing.isBefore(deadline))
                .orElse(deadline);
    }

    private Settings settings(Store store, List<Day> days) {
        return new Settings(store.getPickupHoldMinutes(), MIN_HOLD_MINUTES, maxHoldMinutes(days), days);
    }

    private List<Day> loadDays(Long storeId) {
        Map<Integer, StoreBusinessHour> existing = existingHours(storeId);
        return IntStream.rangeClosed(1, 7).mapToObj(day -> {
            StoreBusinessHour hour = existing.get(day);
            return hour == null ? new Day(day, null, null, null, true)
                    : new Day(day, hour.getOpenTime(), hour.getCloseTime(), hour.getLastOrderTime(), hour.isClosed());
        }).toList();
    }

    private Map<Integer, StoreBusinessHour> existingHours(Long storeId) {
        return hours.findByIdStoreIdOrderByIdDayOfWeek(storeId).stream()
                .collect(Collectors.toMap(StoreBusinessHour::getDayOfWeek, Function.identity()));
    }

    private Integer maxHoldMinutes(List<Day> days) {
        List<Day> open = days.stream().filter(day -> !day.closed()).toList();
        if (open.stream().anyMatch(day -> day.closeTime() == null || day.lastOrderTime() == null)) {
            return null;
        }
        var shortest = open.stream().mapToInt(day -> Math.toIntExact(ChronoUnit.MINUTES.between(day.lastOrderTime(), day.closeTime())))
                .min();
        return shortest.isPresent() ? shortest.getAsInt() : null;
    }

    private Day validateDay(Day day) {
        if (day.closed()) {
            return new Day(day.dayOfWeek(), null, null, null, true);
        }
        if (day.openTime() == null || day.closeTime() == null || day.lastOrderTime() == null
                || day.lastOrderTime().isBefore(day.openTime()) || !day.lastOrderTime().isBefore(day.closeTime())) {
            throw invalid("영업일은 영업 시작, 라스트오더, 당일 마감 시간을 순서에 맞게 입력해 주세요.");
        }
        return day;
    }

    private void requireStaff(AuthUser staff, boolean ownerOnly) {
        if (staff.type() != AuthUser.SubjectType.STAFF || (staff.role() != AuthUser.Role.OWNER
                && (ownerOnly || staff.role() != AuthUser.Role.STAFF))) {
            throw new BusinessException(StoreErrorCode.FORBIDDEN);
        }
    }

    private void checkCurrentAccount(AuthUser staff, Long storeId) {
        staffAccounts.findById(staff.id())
                .filter(account -> account.active() && account.role().equals(staff.role().name())
                        && Objects.equals(account.merchantId(), staff.merchantId()))
                .orElseThrow(() -> new BusinessException(StoreErrorCode.FORBIDDEN));
        access.check(staff, storeId);
    }

    private Store findStore(Long storeId) {
        return stores.findById(storeId).orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
    }

    private BusinessException invalid(String message) {
        return new BusinessException(CommonErrorCode.VALIDATION_FAILED, message);
    }
}
