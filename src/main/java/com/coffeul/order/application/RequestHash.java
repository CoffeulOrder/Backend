package com.coffeul.order.application;

import com.coffeul.order.presentation.OrderCreateRequest;
import com.coffeul.order.domain.Order;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.stream.Collectors;

/**
 * 같은 Idempotency-Key로 다른 내용의 주문이 오면 OD010으로 막기 위한 요청 본문 해시.
 * (rules.py: "Idempotency-Key + 정규화한 요청 본문 SHA-256(request_hash)로 재요청 판별")
 */
final class RequestHash {

    private RequestHash() {
    }

    static String of(OrderCreateRequest request) {
        // 빈 요청사항 자리와 구분자는 유지해 기존의 메모 없는 주문 해시와 호환한다.
        return of(request, null);
    }

    static boolean matches(OrderCreateRequest request, Order order) {
        if (order.getRequestHash().equals(of(request))) {
            return true;
        }
        // 과거 주문은 저장된 메모로만 이전 해시를 재구성한다. 새 입력은 멱등성에 영향을 주지 않는다.
        return order.getRequestMemo() != null
                && order.getRequestHash().equals(of(request, order.getRequestMemo()));
    }

    private static String of(OrderCreateRequest request, String legacyMemo) {
        String canonical = request.storeId() + "|"
                + request.items().stream()
                        .map(i -> i.menuId() + ":" + i.quantity() + ":"
                                + (i.optionItemIds() == null ? "" : i.optionItemIds().stream()
                                        .sorted().map(String::valueOf).collect(Collectors.joining(","))))
                        .collect(Collectors.joining(";"))
                + "|" + (legacyMemo == null ? "" : legacyMemo)
                + "|" + request.withdrawalLimitAgreed();
        if (request.fulfillmentType() != null) {
            canonical += "|" + request.fulfillmentType();
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no available", e);
        }
    }
}
