package com.coffeul.store.api;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

public interface StoreBusinessHoursPort {

    /** Returns the first scheduled opening on a business date strictly after the given date. */
    Optional<LocalDateTime> findNextOpening(Long storeId, LocalDate afterDate);
}
