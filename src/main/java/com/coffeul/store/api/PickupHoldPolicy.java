package com.coffeul.store.api;

import java.time.Instant;
import java.time.LocalDate;

public interface PickupHoldPolicy {

    int DEFAULT_MINUTES = 20;

    Instant cleanupAvailableAt(Long storeId, LocalDate businessDate, Instant readyAt);
}
