package com.coffeul.order.infrastructure;

import com.coffeul.menu.api.PopularMenuPort;
import com.coffeul.order.domain.Order;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 어제까지 7일(영업일 기준) 동안 그 메뉴가 담긴 결제 완료 주문 건수의 상위 N개 중 최소 건수를 넘긴 것.
 * 오늘 주문은 세지 않으므로 하루 동안 결과가 바뀌지 않는다 — 별도 배치 없이 "매일 새벽 계산"과 같다.
 */
@Component
public class PopularMenuAdapter implements PopularMenuPort {

    private static final int WINDOW_DAYS = 7;
    private static final List<String> SOLD_STATUSES = List.of(
            Order.STATUS_REQUESTED, Order.STATUS_ACCEPTED, Order.STATUS_MAKING, Order.STATUS_READY,
            Order.STATUS_COMPLETED, Order.STATUS_UNCLAIMED, Order.STATUS_PARTIALLY_REFUNDED);

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final ZoneId businessZone;
    private final int limit;
    private final int minOrders;

    public PopularMenuAdapter(NamedParameterJdbcTemplate jdbc, ObjectProvider<Clock> clocks,
                              @Value("${coffeul.business-zone:Asia/Seoul}") String businessZone,
                              @Value("${coffeul.menu.popular.limit:3}") int limit,
                              @Value("${coffeul.menu.popular.min-orders:3}") int minOrders) {
        this.jdbc = jdbc;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.businessZone = ZoneId.of(businessZone);
        this.limit = limit;
        this.minOrders = minOrders;
    }

    @Override
    public Set<Long> popularMenuIds(Long storeId, Collection<Long> candidateMenuIds) {
        if (candidateMenuIds.isEmpty()) {
            return Set.of();
        }
        LocalDate today = LocalDate.ofInstant(clock.instant(), businessZone);
        var parameters = new MapSqlParameterSource()
                .addValue("storeId", storeId)
                .addValue("menuIds", candidateMenuIds)
                .addValue("statuses", SOLD_STATUSES)
                .addValue("from", today.minusDays(WINDOW_DAYS))
                .addValue("today", today)
                .addValue("minOrders", minOrders)
                .addValue("limit", limit);
        return Set.copyOf(jdbc.queryForList("""
                SELECT l.menu_item_id FROM orders o JOIN order_line l ON l.order_id = o.id
                WHERE o.store_id = :storeId AND o.business_date >= :from AND o.business_date < :today
                  AND o.status IN (:statuses) AND l.menu_item_id IN (:menuIds)
                GROUP BY l.menu_item_id
                HAVING COUNT(DISTINCT o.id) > :minOrders
                ORDER BY COUNT(DISTINCT o.id) DESC, l.menu_item_id
                LIMIT :limit
                """, parameters, Long.class));
    }
}
