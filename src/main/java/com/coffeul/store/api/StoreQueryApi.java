package com.coffeul.store.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Optional;

/** 다른 모듈이 매장 존재 · 영업 상태를 확인할 때 쓰는 포트. */
public interface StoreQueryApi {

    Optional<StoreView> findById(Long storeId);

    boolean isReviewCustomer(Long memberId);

    Optional<StoreView> findForCustomer(Long storeId, Long memberId);

    Optional<ReceiptStore> findReceiptStore(Long storeId);

    record ReceiptStore(Long storeId, String name, ReceiptSeller seller) { }

    @Schema(requiredProperties = {"businessName", "representativeName", "businessRegistrationNumber", "phone", "address"})
    record ReceiptSeller(String businessName, String representativeName, String businessRegistrationNumber,
                         String phone, String address) { }
}
