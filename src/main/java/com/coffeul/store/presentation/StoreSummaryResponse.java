package com.coffeul.store.presentation;

import java.math.BigDecimal;

public record StoreSummaryResponse(Long storeId, String name, String location, String status,
                                   BigDecimal latitude, BigDecimal longitude) {
}
