package com.coffeul.order.application;

import com.coffeul.order.domain.OrderLine;
import com.coffeul.order.domain.OrderLineOption;
import com.coffeul.order.infrastructure.OrderLineOptionRepository;
import com.coffeul.order.infrastructure.OrderLineRepository;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 목록 크기와 무관하게 주문 항목·옵션을 각각 한 번에 읽는다. 현재 메뉴 대신 주문 스냅샷을 쓴다. */
@Component
public class OrderStaffItemsReader {

    private final OrderLineRepository lines;
    private final OrderLineOptionRepository options;

    public OrderStaffItemsReader(OrderLineRepository lines, OrderLineOptionRepository options) {
        this.lines = lines;
        this.options = options;
    }

    public record Option(Long optionItemId, String groupName, String name, int priceDelta) {
    }

    public record Line(Long menuId, String menuName, List<String> options, int unitPrice, int quantity,
                       int lineAmount, List<Option> optionDetails) {
    }

    public Map<Long, List<Line>> read(Collection<Long> orderIds) {
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        List<OrderLine> orderLines = lines.findByOrderIdInOrderByIdAsc(orderIds);
        if (orderLines.isEmpty()) {
            return Map.of();
        }
        List<Long> lineIds = orderLines.stream().map(OrderLine::getId).toList();
        Map<Long, List<OrderLineOption>> optionsByLine = options.findByOrderLineIdInOrderByIdAsc(lineIds).stream()
                .collect(Collectors.groupingBy(OrderLineOption::getOrderLineId, LinkedHashMap::new, Collectors.toList()));
        return orderLines.stream().collect(Collectors.groupingBy(OrderLine::getOrderId, LinkedHashMap::new,
                Collectors.mapping(line -> toLine(line, optionsByLine.getOrDefault(line.getId(), List.of())),
                        Collectors.toList())));
    }

    private Line toLine(OrderLine line, List<OrderLineOption> selectedOptions) {
        List<Option> details = selectedOptions.stream()
                .map(option -> new Option(option.getOptionItemId(), option.getOptionGroupNameSnapshot(),
                        option.getOptionItemNameSnapshot(), option.getPriceDeltaSnapshot()))
                .toList();
        return new Line(line.getMenuItemId(), line.getMenuNameSnapshot(),
                details.stream().map(Option::name).toList(), line.getUnitPrice(), line.getQuantity(),
                line.getLineAmount(), details);
    }
}
