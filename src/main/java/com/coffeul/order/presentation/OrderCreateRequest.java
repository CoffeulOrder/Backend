package com.coffeul.order.presentation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** MS-16 요청 본문. 구버전 수령방법 태그만 해석하고 자유 요청사항은 저장하지 않는다. */
public record OrderCreateRequest(
        Long storeId,
        List<Item> items,
        @Schema(description = "수령방법. 생략 가능하며 미지정 값은 응답에서 생략한다.",
                allowableValues = {"DINE_IN", "TAKEOUT"})
        String fulfillmentType,
        Boolean withdrawalLimitAgreed,
        @JsonProperty(value = "requestMemo", access = JsonProperty.Access.WRITE_ONLY)
        @Schema(hidden = true)
        JsonNode legacyRequestMemo
) {
    public OrderCreateRequest(Long storeId, List<Item> items, String fulfillmentType, Boolean withdrawalLimitAgreed) {
        this(storeId, items, fulfillmentType, withdrawalLimitAgreed, null);
    }

    public record Item(Long menuId, Integer quantity, List<Long> optionItemIds) {
    }
}
