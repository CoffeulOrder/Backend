package com.coffeul.order.domain;

import com.coffeul.menu.api.MenuItemView;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MenuSelectionValidatorTest {

    // MS-11 예시와 같은 값: 아메리카노 R 1,500 / L +500, 온도 HOT·ICE(둘 다 +0)
    private static final MenuItemView.OptionItemView HOT = new MenuItemView.OptionItemView(1L, 1L, "HOT", 0, false);
    private static final MenuItemView.OptionItemView ICE = new MenuItemView.OptionItemView(2L, 1L, "ICE", 0, false);
    private static final MenuItemView.OptionItemView SIZE_R = new MenuItemView.OptionItemView(3L, 2L, "R", 0, false);
    private static final MenuItemView.OptionItemView SIZE_L = new MenuItemView.OptionItemView(4L, 2L, "L", 500, false);
    private static final MenuItemView.OptionItemView SIZE_L_SOLD_OUT = new MenuItemView.OptionItemView(4L, 2L, "L", 500, true);

    private static final MenuItemView.OptionGroupView TEMP_GROUP =
            new MenuItemView.OptionGroupView(1L, "온도", true, 1, 1, List.of(HOT, ICE));

    private static MenuItemView americano(MenuItemView.OptionItemView sizeL) {
        MenuItemView.OptionGroupView sizeGroup =
                new MenuItemView.OptionGroupView(2L, "사이즈", true, 1, 1, List.of(SIZE_R, sizeL));
        return new MenuItemView(1L, 1L, "아메리카노", 1500, false, List.of(TEMP_GROUP, sizeGroup));
    }

    @Test
    void validSelectionSumsDeltasAndEchoesNames() {
        var result = MenuSelectionValidator.validate(americano(SIZE_L), List.of(2L, 4L)); // ICE · L

        assertEquals(500, result.optionPriceDeltaSum());
        assertEquals(2, result.selectedOptions().size());
        assertEquals("ICE", result.selectedOptions().get(0).itemName());
        assertEquals("L", result.selectedOptions().get(1).itemName());
    }

    @Test
    void missingRequiredGroupThrows() {
        // 사이즈를 아예 안 고름 — required=true, minSelect=1인데 0개
        assertThrows(InvalidOptionSelectionException.class,
                () -> MenuSelectionValidator.validate(americano(SIZE_L), List.of(1L)));
    }

    @Test
    void soldOutOptionThrows() {
        assertThrows(InvalidOptionSelectionException.class,
                () -> MenuSelectionValidator.validate(americano(SIZE_L_SOLD_OUT), List.of(1L, 4L)));
    }

    @Test
    void unknownOptionItemIdThrows() {
        // 이 메뉴 소속이 아닌 optionItemId(999)가 섞여 들어옴
        assertThrows(InvalidOptionSelectionException.class,
                () -> MenuSelectionValidator.validate(americano(SIZE_L), List.of(1L, 3L, 999L)));
    }

    @Test
    void noOptionGroupsMenuAllowsEmptySelection() {
        MenuItemView noOptions = new MenuItemView(9L, 1L, "에스프레소", 2000, false, List.of());
        var result = MenuSelectionValidator.validate(noOptions, List.of());
        assertEquals(0, result.optionPriceDeltaSum());
        assertEquals(0, result.selectedOptions().size());
    }

    @Test
    void optionDeltaSumOverIntMaxThrows() {
        // 1,500,000,000 + 1,500,000,000 = 3,000,000,000 → int로 감기면 음수가 된다
        var first = new MenuItemView.OptionItemView(11L, 5L, "A", 1_500_000_000, false);
        var second = new MenuItemView.OptionItemView(12L, 5L, "B", 1_500_000_000, false);
        var group = new MenuItemView.OptionGroupView(5L, "추가", true, 2, 2, List.of(first, second));
        var menu = new MenuItemView(7L, 1L, "옵션만큰메뉴", 0, false, List.of(group));

        assertThrows(OrderAmountOverflowException.class,
                () -> MenuSelectionValidator.validate(menu, List.of(11L, 12L)));
    }

    @Test
    void optionDeltaSumExactlyIntMaxIsAllowed() {
        var first = new MenuItemView.OptionItemView(11L, 5L, "A", 1_000_000_000, false);
        var second = new MenuItemView.OptionItemView(12L, 5L, "B", 1_147_483_647, false);
        var group = new MenuItemView.OptionGroupView(5L, "추가", true, 2, 2, List.of(first, second));
        var menu = new MenuItemView(7L, 1L, "옵션경계메뉴", 0, false, List.of(group));

        assertEquals(Integer.MAX_VALUE, MenuSelectionValidator.validate(menu, List.of(11L, 12L)).optionPriceDeltaSum());
    }

    @Test
    void selectOptionsChecksRulesWithoutSummingPrices() {
        // 접수 가능 여부 재검사는 합계가 필요 없다 — 추가금 합이 int를 넘어도 선택 규칙만 보고 통과해야 한다
        var first = new MenuItemView.OptionItemView(11L, 5L, "A", 1_500_000_000, false);
        var second = new MenuItemView.OptionItemView(12L, 5L, "B", 1_500_000_000, false);
        var group = new MenuItemView.OptionGroupView(5L, "추가", true, 2, 2, List.of(first, second));
        var menu = new MenuItemView(7L, 1L, "옵션만큰메뉴", 0, false, List.of(group));

        var selected = MenuSelectionValidator.selectOptions(menu, List.of(11L, 12L));

        assertEquals(2, selected.size());
        assertEquals("A", selected.get(0).itemName());
        assertEquals("B", selected.get(1).itemName());
    }

    @Test
    void selectOptionsStillEnforcesSelectionRules() {
        assertThrows(InvalidOptionSelectionException.class,
                () -> MenuSelectionValidator.selectOptions(americano(SIZE_L_SOLD_OUT), List.of(1L, 4L)));
        assertThrows(InvalidOptionSelectionException.class,
                () -> MenuSelectionValidator.selectOptions(americano(SIZE_L), List.of(1L)));
    }

    @Test
    void invalidSelectionIsReportedBeforeOptionSumOverflow() {
        // 첫 그룹의 추가금 합이 int를 넘고 둘째 그룹의 선택이 잘못돼도, 선택 오류(OD003 쪽)를 먼저 낸다
        var big1 = new MenuItemView.OptionItemView(21L, 8L, "A", 1_500_000_000, false);
        var big2 = new MenuItemView.OptionItemView(22L, 8L, "B", 1_500_000_000, false);
        var overflowGroup = new MenuItemView.OptionGroupView(8L, "추가", true, 2, 2, List.of(big1, big2));
        var requiredGroup = new MenuItemView.OptionGroupView(9L, "필수", true, 1, 1,
                List.of(new MenuItemView.OptionItemView(23L, 9L, "X", 0, false)));
        var menu = new MenuItemView(7L, 1L, "복합메뉴", 0, false, List.of(overflowGroup, requiredGroup));

        assertThrows(InvalidOptionSelectionException.class,
                () -> MenuSelectionValidator.validate(menu, List.of(21L, 22L)));
    }
}
