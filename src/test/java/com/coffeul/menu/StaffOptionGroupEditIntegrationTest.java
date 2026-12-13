package com.coffeul.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** B-2: 옵션 그룹 생성(option-groups)과 메뉴 수정 시 옵션 그룹 맞추기. */
class StaffOptionGroupEditIntegrationTest extends AbstractStaffMenuEditTest {

    private Map<String, Object> newGroupBody(List<Long> menuIds) {
        return obj("group", group("시럽", false, option("바닐라", 300), option("헤이즐넛", 400)), "menuIds", menuIds);
    }

    /** 이 매장 메뉴들에 걸린 옵션 그룹 수(제거 표시된 것까지). 다른 테스트가 같은 DB를 써서 전체 COUNT는 못 쓴다. */
    private int groupCountInStore() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM option_group g JOIN menu_item m ON m.id=g.menu_item_id "
                + "WHERE m.store_id IN (?,?)", Integer.class, storeId, otherStoreId);
    }

    private int activeGroupCount(long menuId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM option_group WHERE menu_item_id=? AND deleted_at IS NULL",
                Integer.class, menuId);
    }

    // ---- POST option-groups -----------------------------------------------------------------

    private List<Map<String, Object>> groupsNamed(String prefix, int count) {
        return IntStream.range(0, count).mapToObj(i -> group(prefix + i, false, option("옵션", 0))).toList();
    }

    @Test
    void aGroupCannotBeAddedPastTheTenGroupLimitAndNothingIsCreated() throws Exception {
        long fullMenu = data(ownerSend(HttpMethod.POST, MENUS,
                withGroups(menuBody("그룹 가득", 3000), groupsNamed("기존", 10)), storeId)
                .andExpect(status().isCreated())).path("menuId").asLong();
        long emptyMenu = createMenu("그룹 없음", 3000);
        int before = groupCountInStore();

        // 한 메뉴라도 한도를 넘으면 다른 메뉴에도 아무것도 만들지 않는다.
        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(emptyMenu, fullMenu)), storeId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("menuIds"));

        assertThat(groupCountInStore()).isEqualTo(before);
        assertThat(activeGroupCount(fullMenu)).isEqualTo(10);
        assertThat(activeGroupCount(emptyMenu)).isZero();
    }

    @Test
    void aGroupCanFillTheMenuUpToTheLimitAndTheFullReplaceStillWorks() throws Exception {
        long menuId = data(ownerSend(HttpMethod.POST, MENUS,
                withGroups(menuBody("아홉 개", 3000), groupsNamed("기존", 9)), storeId)
                .andExpect(status().isCreated())).path("menuId").asLong();

        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(menuId)), storeId)
                .andExpect(status().isCreated());
        assertThat(activeGroupCount(menuId)).isEqualTo(10);

        // 열 개가 된 메뉴를 앱이 그대로 다시 저장해도 막히지 않는다.
        List<Map<String, Object>> sameTen = new java.util.ArrayList<>(groupsNamed("기존", 9));
        sameTen.add(group("시럽", false, option("바닐라", 300), option("헤이즐넛", 400)));
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", withGroups(menuBody("아홉 개", 3000), sameTen), storeId, menuId)
                .andExpect(status().isOk());

        ownerSend(HttpMethod.POST, OPTION_GROUPS, obj("group", group("열한째", false, option("a", 0)),
                "menuIds", List.of(menuId)), storeId)
                .andExpect(status().isBadRequest());
    }

    @Test
    void retiredGroupsDoNotCountTowardsTheLimit() throws Exception {
        long menuId = data(ownerSend(HttpMethod.POST, MENUS,
                withGroups(menuBody("은퇴 그룹", 3000), groupsNamed("기존", 10)), storeId)
                .andExpect(status().isCreated())).path("menuId").asLong();
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", withGroups(menuBody("은퇴 그룹", 3000), groupsNamed("기존", 4)),
                storeId, menuId).andExpect(status().isOk());
        assertThat(activeGroupCount(menuId)).isEqualTo(4);

        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(menuId)), storeId)
                .andExpect(status().isCreated());
        assertThat(activeGroupCount(menuId)).isEqualTo(5);
    }

    private Map<String, Object> withGroups(Map<String, Object> body, List<Map<String, Object>> groups) {
        body.put("optionGroups", groups);
        return body;
    }

    @Test
    void addsAnIndependentCopyOfTheGroupToEveryListedMenu() throws Exception {
        long first = createMenu("메뉴 하나", 3000);
        long second = createMenu("메뉴 둘", 3200);

        var result = ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(first, second)), storeId)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.createdGroups.length()").value(2))
                .andExpect(jsonPath("$.data.createdGroups[0].menuId").value(first))
                .andExpect(jsonPath("$.data.createdGroups[1].menuId").value(second));
        long firstGroup = data(result).at("/createdGroups/0/optionGroupId").asLong();
        long secondGroup = data(result).at("/createdGroups/1/optionGroupId").asLong();
        assertThat(firstGroup).isNotEqualTo(secondGroup);

        assertThat(jdbc.queryForMap("SELECT menu_item_id, name, option_type, is_required, min_select, max_select "
                + "FROM option_group WHERE id=?", firstGroup))
                .containsEntry("menu_item_id", first).containsEntry("name", "시럽")
                .containsEntry("option_type", "EXTRA").containsEntry("min_select", 0).containsEntry("max_select", 1);
        assertThat(jdbc.queryForList("SELECT name FROM option_item WHERE option_group_id=? ORDER BY sort_order",
                String.class, secondGroup)).containsExactly("바닐라", "헤이즐넛");

        send(HttpMethod.GET, MENUS, owner, null, null, storeId)
                .andExpect(jsonPath("$.data[0].optionGroups[0].name").value("시럽"))
                .andExpect(jsonPath("$.data[0].optionGroups[0].required").value(false))
                .andExpect(jsonPath("$.data[0].optionGroups[0].options[1].priceDelta").value(400))
                .andExpect(jsonPath("$.data[1].optionGroups[0].optionGroupId").value(secondGroup));

        // 복제본이라 한 메뉴의 옵션 품절이 다른 메뉴에 번지지 않는다.
        long firstVanilla = jdbc.queryForObject("SELECT id FROM option_item WHERE option_group_id=? AND name='바닐라'",
                Long.class, firstGroup);
        send(HttpMethod.PATCH, "/api/v1/staff/stores/{storeId}/option-items/{id}/sold-out", owner, null,
                Map.of("soldOut", true), storeId, firstVanilla).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM option_item WHERE option_group_id=? AND is_sold_out",
                Integer.class, secondGroup)).isZero();
    }

    @Test
    void appendsAfterTheMenusExistingGroupsAndInfersTheTypeFromTheName() throws Exception {
        long menuId = createMenu("순서 메뉴", 3000);
        ownerSend(HttpMethod.POST, OPTION_GROUPS,
                obj("group", group("온도", true, option("HOT", 0), option("ICE", 0)), "menuIds", List.of(menuId)), storeId)
                .andExpect(status().isCreated());
        ownerSend(HttpMethod.POST, OPTION_GROUPS,
                obj("group", group("사이즈", true, option("R", 0), option("L", 500)), "menuIds", List.of(menuId)), storeId)
                .andExpect(status().isCreated());
        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(menuId)), storeId).andExpect(status().isCreated());

        assertThat(jdbc.queryForList("SELECT name FROM option_group WHERE menu_item_id=? ORDER BY sort_order, id",
                String.class, menuId)).containsExactly("온도", "사이즈", "시럽");
        assertThat(jdbc.queryForList("SELECT option_type FROM option_group WHERE menu_item_id=? ORDER BY sort_order, id",
                String.class, menuId)).containsExactly("TEMPERATURE", "SIZE", "EXTRA");
        assertThat(jdbc.queryForList("SELECT min_select FROM option_group WHERE menu_item_id=? ORDER BY sort_order, id",
                Integer.class, menuId)).containsExactly(1, 1, 0);
    }

    @Test
    void honorsAnExplicitMaxSelect() throws Exception {
        long menuId = createMenu("다중 선택", 3000);
        var group = obj("name", "토핑", "required", false, "maxSelect", 2,
                "options", List.of(option("샷", 500), option("휘핑", 300), option("시럽", 200)));
        ownerSend(HttpMethod.POST, OPTION_GROUPS, obj("group", group, "menuIds", List.of(menuId)), storeId)
                .andExpect(status().isCreated());
        send(HttpMethod.GET, MENUS, owner, null, null, storeId)
                .andExpect(jsonPath("$.data[0].optionGroups[0].maxSelect").value(2));
    }

    @Test
    void failsAsAWholeWhenAnyMenuBelongsToAnotherStore() throws Exception {
        long mine = createMenu("내 메뉴", 3000);
        long foreign = fixtures.createMenuItem(otherStoreId, "남의 메뉴", 1000, false);
        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(mine, foreign)), storeId)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(mine, Long.MAX_VALUE)), storeId)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
        assertThat(groupCountInStore()).isZero();
    }

    @Test
    void failsAsAWholeWhenOneMenuAlreadyHasAGroupWithTheSameName() throws Exception {
        long plain = createMenu("옵션 없음", 3000);
        long taken = createMenu("이미 시럽", 3000);
        fixtures.createOptionGroup(taken, "시럽", "EXTRA", false, 0, 1);

        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(plain, taken)), storeId)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MN003"));
        assertThat(activeGroupCount(plain)).isZero();
        assertThat(activeGroupCount(taken)).isEqualTo(1);
    }

    @Test
    void aDeletedMenuCannotReceiveAGroup() throws Exception {
        long live = createMenu("살아있는 메뉴", 3000);
        long deleted = createMenu("지운 메뉴", 3000);
        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, deleted).andExpect(status().isOk());
        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(live, deleted)), storeId)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
        assertThat(activeGroupCount(live)).isZero();
    }

    @Test
    void repeatedMenuIdsAreAppliedOnce() throws Exception {
        long menuId = createMenu("중복 지정", 3000);
        ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(menuId, menuId)), storeId)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.createdGroups.length()").value(1));
        assertThat(activeGroupCount(menuId)).isEqualTo(1);
    }

    @Test
    void aFormerlyRemovedGroupOfTheSameNameIsRevivedWithTheNewDefinition() throws Exception {
        long menuId = createMenu("되살림", 3000);
        long oldGroup = fixtures.createOptionGroup(menuId, "시럽", "EXTRA", true, 1, 1);
        long oldVanilla = fixtures.createOptionItem(oldGroup, "바닐라", 100, false);
        long oldOther = fixtures.createOptionItem(oldGroup, "모카", 100, false);
        jdbc.update("UPDATE option_group SET deleted_at=UTC_TIMESTAMP(6) WHERE id=?", oldGroup);
        jdbc.update("UPDATE option_item SET deleted_at=UTC_TIMESTAMP(6) WHERE option_group_id=?", oldGroup);

        var result = ownerSend(HttpMethod.POST, OPTION_GROUPS, newGroupBody(List.of(menuId)), storeId)
                .andExpect(status().isCreated());

        assertThat(data(result).at("/createdGroups/0/optionGroupId").asLong()).isEqualTo(oldGroup);
        assertThat(jdbc.queryForMap("SELECT is_required, deleted_at FROM option_group WHERE id=?", oldGroup))
                .containsEntry("is_required", false).containsEntry("deleted_at", null);
        assertThat(jdbc.queryForObject("SELECT price_delta FROM option_item WHERE id=?", Integer.class, oldVanilla))
                .isEqualTo(300);
        assertThat(jdbc.queryForObject("SELECT deleted_at FROM option_item WHERE id=?", java.sql.Timestamp.class, oldOther))
                .isNotNull();
        assertThat(jdbc.queryForList("SELECT name FROM option_item WHERE option_group_id=? AND deleted_at IS NULL "
                + "ORDER BY sort_order", String.class, oldGroup)).containsExactly("바닐라", "헤이즐넛");
    }

    static Stream<Arguments> invalidGroupRequests() {
        return Stream.of(
                invalid("menuIds 없음", "menuIds", body -> body.remove("menuIds")),
                invalid("menuIds 비어 있음", "menuIds", body -> body.put("menuIds", List.of())),
                invalid("menuIds 51개", "menuIds",
                        body -> body.put("menuIds", IntStream.rangeClosed(1, 51).mapToObj(Long::valueOf).toList())),
                invalid("group 없음", "group", body -> body.remove("group")),
                invalid("그룹 이름 공백", "group.name", body -> body.put("group", group(" ", true, option("a", 0)))),
                invalid("그룹 이름 31자", "group.name",
                        body -> body.put("group", group("가".repeat(31), true, option("a", 0)))),
                invalid("필수 여부 없음", "group.required",
                        body -> body.put("group", obj("name", "시럽", "options", List.of(option("a", 0))))),
                invalid("옵션 없음", "group.options", body -> body.put("group", group("시럽", true))),
                invalid("옵션 21개", "group.options", body -> body.put("group", obj("name", "시럽", "required", true,
                        "options", IntStream.range(0, 21).mapToObj(i -> option("옵션" + i, 0)).toList()))),
                invalid("옵션 이름 중복", "group.options",
                        body -> body.put("group", group("시럽", true, option("a", 0), option("A", 0)))),
                invalid("옵션 이름 31자", "group.options[0].name",
                        body -> body.put("group", group("시럽", true, option("나".repeat(31), 0)))),
                invalid("추가금 음수", "group.options[0].priceDelta",
                        body -> body.put("group", group("시럽", true, option("a", -1)))),
                invalid("최대 선택 0", "group.maxSelect", body -> body.put("group",
                        obj("name", "시럽", "required", true, "maxSelect", 0, "options", List.of(option("a", 0))))),
                invalid("최대 선택이 옵션 수 초과", "group.maxSelect", body -> body.put("group",
                        obj("name", "시럽", "required", true, "maxSelect", 2, "options", List.of(option("a", 0))))));
    }

    private static Arguments invalid(String label, String field, Consumer<Map<String, Object>> change) {
        return Arguments.of(label, field, change);
    }

    @ParameterizedTest(name = "그룹 생성 거절: {0}")
    @MethodSource("invalidGroupRequests")
    void rejectsInvalidInputWithoutWriting(String label, String field, Consumer<Map<String, Object>> change)
            throws Exception {
        long menuId = createMenu("검증 대상", 3000);
        var body = newGroupBody(List.of(menuId));
        change.accept(body);
        ownerSend(HttpMethod.POST, OPTION_GROUPS, body, storeId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[?(@.field=='" + field + "')]").exists());
        assertThat(groupCountInStore()).isZero();
    }

    // ---- PUT /menus/{id} 의 optionGroups -----------------------------------------------------

    @Test
    void putKeepsMatchingGroupsAndOptionsUpdatesThemAndRetiresTheRest() throws Exception {
        long menuId = fixtures.createMenuItem(storeId, "맞추기 메뉴", 3000, false);
        fixtures.linkMenuItemToCategory(menuId, categoryId);
        long size = fixtures.createOptionGroup(menuId, "사이즈", "SIZE", true, 1, 1);
        long regular = fixtures.createOptionItem(size, "R", 0, true);
        long large = fixtures.createOptionItem(size, "L", 500, false);
        long temperature = fixtures.createOptionGroup(menuId, "온도", "TEMPERATURE", true, 1, 1);
        long hot = fixtures.createOptionItem(temperature, "HOT", 0, true);
        jdbc.update("UPDATE option_item SET is_sold_out=TRUE WHERE id=?", large);

        var body = obj("name", "맞추기 메뉴", "price", 3000, "visible", true, "optionGroups", List.of(
                group("사이즈", false, option("R", 0), option("L", 700), option("XL", 1000))));
        var result = ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", body, storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.optionGroups.length()").value(1))
                .andExpect(jsonPath("$.data.optionGroups[0].optionGroupId").value(size))
                .andExpect(jsonPath("$.data.optionGroups[0].required").value(false))
                .andExpect(jsonPath("$.data.optionGroups[0].options.length()").value(3))
                .andExpect(jsonPath("$.data.optionGroups[0].options[0].optionItemId").value(regular))
                .andExpect(jsonPath("$.data.optionGroups[0].options[1].optionItemId").value(large))
                .andExpect(jsonPath("$.data.optionGroups[0].options[1].priceDelta").value(700))
                .andExpect(jsonPath("$.data.optionGroups[0].options[1].soldOut").value(true))
                .andExpect(jsonPath("$.data.optionGroups[0].options[2].name").value("XL"));
        assertThat(data(result).at("/optionGroups/0/options/2/optionItemId").asLong()).isNotIn(regular, large);

        assertThat(jdbc.queryForObject("SELECT deleted_at FROM option_group WHERE id=?", java.sql.Timestamp.class, temperature))
                .isNotNull();
        assertThat(jdbc.queryForObject("SELECT deleted_at FROM option_item WHERE id=?", java.sql.Timestamp.class, hot))
                .isNotNull();
        assertThat(jdbc.queryForObject("SELECT min_select FROM option_group WHERE id=?", Integer.class, size)).isZero();
        // 고객 화면에는 새 구성만 보인다.
        jdbc.update("UPDATE store SET status='OPEN' WHERE id=?", storeId);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/stores/{storeId}/menus/{menuId}", storeId, menuId).header("Authorization", customer))
                .andExpect(jsonPath("$.data.optionGroups.length()").value(1))
                .andExpect(jsonPath("$.data.optionGroups[0].options.length()").value(3));
    }

    @Test
    void putKeepsAnExistingGroupsMaxSelectWhenTheRequestDoesNotCarryOne() throws Exception {
        long menuId = createMenu("최대 선택 유지", 3000);
        long group = fixtures.createOptionGroup(menuId, "토핑", "EXTRA", false, 0, 2);
        fixtures.createOptionItem(group, "샷", 500, false);
        fixtures.createOptionItem(group, "휘핑", 300, false);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "최대 선택 유지", "price", 3000,
                "optionGroups", List.of(group("토핑", true, option("샷", 500), option("휘핑", 300)))), storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.optionGroups[0].maxSelect").value(2))
                .andExpect(jsonPath("$.data.optionGroups[0].required").value(true));
        assertThat(jdbc.queryForObject("SELECT min_select FROM option_group WHERE id=?", Integer.class, group)).isEqualTo(1);
    }

    @Test
    void putWithAnEmptyListRemovesEveryGroup() throws Exception {
        long menuId = createMenu("전부 제거", 3000);
        fixtures.createOptionItem(fixtures.createOptionGroup(menuId, "사이즈", "SIZE", true, 1, 1), "R", 0, true);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "전부 제거", "price", 3000, "optionGroups", List.of()), storeId, menuId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.optionGroups").isEmpty());
        assertThat(activeGroupCount(menuId)).isZero();
    }

    @Test
    void putCreatesNewGroupsWithAnInferredTypeAndAppendsThem() throws Exception {
        long menuId = createMenu("새 그룹", 3000);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "새 그룹", "price", 3000, "optionGroups", List.of(
                group("온도", true, option("HOT", 0), option("ICE", 0)), group("시럽", false, option("바닐라", 300)))),
                storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.optionGroups[0].name").value("온도"))
                .andExpect(jsonPath("$.data.optionGroups[1].name").value("시럽"));
        assertThat(jdbc.queryForList("SELECT option_type FROM option_group WHERE menu_item_id=? ORDER BY sort_order",
                String.class, menuId)).containsExactly("TEMPERATURE", "EXTRA");
    }

    @Test
    void putReordersGroupsToTheRequestOrder() throws Exception {
        long menuId = createMenu("순서 변경", 3000);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "순서 변경", "price", 3000, "optionGroups", List.of(
                group("가", false, option("a", 0)), group("나", false, option("a", 0)))), storeId, menuId)
                .andExpect(status().isOk());
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "순서 변경", "price", 3000, "optionGroups", List.of(
                group("나", false, option("a", 0)), group("가", false, option("a", 0)))), storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.optionGroups[0].name").value("나"))
                .andExpect(jsonPath("$.data.optionGroups[1].name").value("가"));
    }

    @Test
    void removedOptionsAreGoneForSoldOutChangesAndComeBackWithTheirOldIdsWhenAddedAgain() throws Exception {
        long menuId = createMenu("제거 후 복원", 3000);
        var withGroup = obj("name", "제거 후 복원", "price", 3000,
                "optionGroups", List.of(group("사이즈", true, option("R", 0), option("L", 500))));
        JsonNode first = data(ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", withGroup, storeId, menuId)
                .andExpect(status().isOk()));
        long groupId = first.at("/optionGroups/0/optionGroupId").asLong();
        long largeId = first.at("/optionGroups/0/options/1/optionItemId").asLong();

        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "제거 후 복원", "price", 3000, "optionGroups", List.of()), storeId, menuId)
                .andExpect(status().isOk());
        send(HttpMethod.PATCH, "/api/v1/staff/stores/{storeId}/option-items/{id}/sold-out", owner, null,
                Map.of("soldOut", true), storeId, largeId)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("C004"));

        JsonNode again = data(ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", withGroup, storeId, menuId)
                .andExpect(status().isOk()));
        assertThat(again.at("/optionGroups/0/optionGroupId").asLong()).isEqualTo(groupId);
        assertThat(again.at("/optionGroups/0/options/1/optionItemId").asLong()).isEqualTo(largeId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM option_group WHERE menu_item_id=?", Integer.class, menuId))
                .isEqualTo(1);
    }

    @Test
    void retiredGroupsAndOptionsDoNotBlockOrdersOfTheRemainingOnes() throws Exception {
        var body = obj("name", "주문 가능", "price", 3000, "categoryId", categoryId, "optionGroups", List.of(
                group("사이즈", true, option("R", 0), option("L", 500))));
        JsonNode created = data(ownerSend(HttpMethod.POST, MENUS, body, storeId));
        long menuId = created.path("menuId").asLong();
        long retiredOption = created.at("/optionGroups/0/options/1/optionItemId").asLong();

        JsonNode edited = data(ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "주문 가능", "price", 3000,
                "optionGroups", List.of(group("사이즈", true, option("R", 0)))), storeId, menuId));
        long keptOption = edited.at("/optionGroups/0/options/0/optionItemId").asLong();
        jdbc.update("UPDATE store SET status='OPEN' WHERE id=?", storeId);

        for (long optionId : List.of(retiredOption, keptOption)) {
            var order = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/orders")
                    .header("Authorization", customer)
                    .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(Map.of("storeId", storeId, "withdrawalLimitAgreed", true,
                            "items", List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of(optionId)))))));
            if (optionId == keptOption) {
                order.andExpect(status().isCreated());
            } else {
                order.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("OD003"));
            }
        }
    }
}
