package com.coffeul.order.presentation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** MS-16 요청 본문. 구버전의 요청사항은 저장하지 않고 무시한다. */
@JsonIgnoreProperties("requestMemo")
public record OrderCreateRequest(
        Long storeId,
        List<Item> items,
        @Schema(description = "수령방법. 생략 시 기존 앱/주문과 호환되는 미지정 값이다.",
                allowableValues = {"DINE_IN", "TAKEOUT"})
        String fulfillmentType,
        Boolean withdrawalLimitAgreed
) {
    public record Item(Long menuId, Integer quantity, List<Long> optionItemIds) {
    }
}
