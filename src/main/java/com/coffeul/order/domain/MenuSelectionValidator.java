package com.coffeul.order.domain;

import com.coffeul.menu.api.MenuItemView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 메뉴의 옵션 그룹 규칙(필수 · min/max · 품절)에 맞춰 고객이 고른 옵션을 검증하고 추가금 합계를 낸다.
 * DB · Spring 없이 도는 순수 함수라 단독으로 단위 테스트한다 (rules.py TEST_STRATEGY).
 */
public final class MenuSelectionValidator {

    private MenuSelectionValidator() {
    }

    public record SelectedOption(Long optionItemId, String groupName, String itemName, int priceDelta) {
    }

    public record Result(int optionPriceDeltaSum, List<SelectedOption> selectedOptions) {
    }

    /** 선택 규칙을 검사하고 옵션 추가금 합계를 낸다. 합계가 int를 넘으면 {@link OrderAmountOverflowException}. */
    public static Result validate(MenuItemView menuItem, List<Long> requestedOptionItemIds) {
        List<SelectedOption> selected = selectOptions(menuItem, requestedOptionItemIds);
        int totalDelta = 0;
        for (SelectedOption option : selected) {
            totalDelta = addDelta(totalDelta, option.priceDelta());
        }
        return new Result(totalDelta, selected);
    }

    /**
     * 선택 규칙(필수 · min/max · 품절 · 소속)만 검사하고 금액은 합산하지 않는다.
     * 결제 확정 시점의 접수 가능 여부 재검사처럼 주문 시점 금액을 이미 확정한 곳은 합계가 필요 없으므로,
     * 그 뒤에 바뀐 옵션 가격 때문에 합산이 넘쳐 정상 결제가 실패하지 않게 이쪽을 쓴다.
     */
    public static List<SelectedOption> selectOptions(MenuItemView menuItem, List<Long> requestedOptionItemIds) {
        Set<Long> remaining = new LinkedHashSet<>(requestedOptionItemIds);
        List<SelectedOption> selected = new ArrayList<>();

        for (MenuItemView.OptionGroupView group : menuItem.optionGroups()) {
            List<MenuItemView.OptionItemView> picked = group.options().stream()
                    .filter(o -> remaining.contains(o.id()))
                    .toList();

            if (picked.size() < group.minSelect() || picked.size() > group.maxSelect()) {
                throw new InvalidOptionSelectionException(menuItem.id(), group.name());
            }
            for (MenuItemView.OptionItemView option : picked) {
                if (option.soldOut()) {
                    throw new InvalidOptionSelectionException(menuItem.id(), group.name());
                }
                selected.add(new SelectedOption(option.id(), group.name(), option.name(), option.priceDelta()));
                remaining.remove(option.id());
            }
        }

        if (!remaining.isEmpty()) {
            // 이 메뉴 소속이 아닌 optionItemId가 섞여 들어옴
            throw new InvalidOptionSelectionException(menuItem.id(), null);
        }
        return selected;
    }

    private static int addDelta(int totalDelta, int priceDelta) {
        try {
            return Math.addExact(totalDelta, priceDelta);
        } catch (ArithmeticException e) {
            throw new OrderAmountOverflowException(
                    "옵션 추가금 합계가 int 범위를 넘음: 누적 " + totalDelta + " + 추가금 " + priceDelta, e);
        }
    }
}
