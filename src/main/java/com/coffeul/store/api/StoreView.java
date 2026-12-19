package com.coffeul.store.api;

import java.math.BigDecimal;
import java.time.Instant;

public record StoreView(Long id, String name, String status, Long schoolId, BigDecimal commissionRate,
                        Instant createdAt, boolean appReview) {

    public boolean isOpen() {
        return "OPEN".equals(status);
    }

    public boolean isClosed() {
        return "CLOSED".equals(status);
    }
}
