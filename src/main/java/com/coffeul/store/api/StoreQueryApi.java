package com.coffeul.store.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Optional;

/** 다른 모듈이 매장 존재 · 영업 상태를 확인할 때 쓰는 포트. */
public interface StoreQueryApi {

    Optional<StoreView> findById(Long storeId);

    /**
     * 매장의 영업 상태(OPEN · PAUSED · CLOSED)를 공유 잠금으로 읽는다. 호출한 트랜잭션이 끝날 때까지 상태를 바꾸는
     * 요청은 기다리고, 이미 커밋된 변경은 반드시 보인다. 영업 상태에 기대어 쓰기를 하는 트랜잭션이 읽은 값과
     * 커밋 사이에 상태가 바뀌지 않게 할 때 쓴다. 매장이 없으면 빈 값.
     * 잠금은 트랜잭션이 끝날 때 풀리므로 **이미 시작된 트랜잭션 안에서만** 부를 수 있다(밖이면 예외).
     */
    Optional<String> findStatusForShare(Long storeId);

    boolean isReviewCustomer(Long memberId);

    Optional<StoreView> findForCustomer(Long storeId, Long memberId);

    Optional<ReceiptStore> findReceiptStore(Long storeId);

    record ReceiptStore(Long storeId, String name, ReceiptSeller seller) { }

    @Schema(requiredProperties = {"businessName", "representativeName", "businessRegistrationNumber", "phone", "address"})
    record ReceiptSeller(String businessName, String representativeName, String businessRegistrationNumber,
                         String phone, String address) { }
}
