package com.coffeul.menu.api;

import java.util.Collection;
import java.util.Set;

/**
 * 인기 메뉴 판정에 필요한 주문 집계 — menu가 정의하고 order가 구현한다.
 * order가 이미 menu.api를 부르고 있어서 menu가 order.api를 직접 부르면 순환 의존이 된다.
 */
public interface PopularMenuPort {

    /** candidateMenuIds 가운데 인기 메뉴의 ID. */
    Set<Long> popularMenuIds(Long storeId, Collection<Long> candidateMenuIds);
}
