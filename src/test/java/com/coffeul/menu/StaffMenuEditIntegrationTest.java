package com.coffeul.menu;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.store.api.StorePinErrorCode;
import com.coffeul.store.api.StorePinVerificationPort;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** B-2: 점주 앱 메뉴 생성 · 수정 · 삭제 · 복구와 MS-12 목록 확장. */
class StaffMenuEditIntegrationTest extends AbstractStaffMenuEditTest {

    // ---- 생성 -------------------------------------------------------------------------------

    @Test
    void createMenuStoresEveryFieldAndReturnsTheStaffListShape() throws Exception {
        String key = imageKey(storeId);
        var body = obj("name", "바닐라 라떼", "price", 4500, "description", "달콤한 라떼", "categoryId", categoryId,
                "imageKey", key, "visible", true,
                "optionGroups", List.of(
                        group("사이즈", true, option("R", 0), option("L", 500)),
                        group("시럽", false, option("바닐라", 300))));

        var result = ownerSend(HttpMethod.POST, MENUS, body, storeId)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.name").value("바닐라 라떼"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.soldOut").value(false))
                .andExpect(jsonPath("$.data.price").value(4500))
                .andExpect(jsonPath("$.data.description").value("달콤한 라떼"))
                .andExpect(jsonPath("$.data.imageKey").value(key))
                .andExpect(jsonPath("$.data.imageUrl").value("https://cdn.test/" + key))
                .andExpect(jsonPath("$.data.categoryIds[0]").value(categoryId))
                .andExpect(jsonPath("$.data.optionGroups.length()").value(2))
                .andExpect(jsonPath("$.data.optionGroups[0].name").value("사이즈"))
                .andExpect(jsonPath("$.data.optionGroups[0].required").value(true))
                .andExpect(jsonPath("$.data.optionGroups[0].maxSelect").value(1))
                .andExpect(jsonPath("$.data.optionGroups[0].options[1].name").value("L"))
                .andExpect(jsonPath("$.data.optionGroups[0].options[1].priceDelta").value(500))
                .andExpect(jsonPath("$.data.optionGroups[0].options[1].soldOut").value(false))
                .andExpect(jsonPath("$.data.optionGroups[1].required").value(false));
        long menuId = data(result).path("menuId").asLong();

        assertThat(jdbc.queryForMap("SELECT store_id, name, base_price, description, image_key, status, is_sold_out "
                + "FROM menu_item WHERE id=?", menuId))
                .containsEntry("name", "바닐라 라떼").containsEntry("base_price", 4500)
                .containsEntry("image_key", key).containsEntry("status", "ACTIVE");
        assertThat(jdbc.queryForList("SELECT category_id FROM menu_item_category WHERE menu_item_id=?", Long.class, menuId))
                .containsExactly(categoryId);
        assertThat(jdbc.queryForList("SELECT option_type FROM option_group WHERE menu_item_id=? ORDER BY sort_order",
                String.class, menuId)).containsExactly("SIZE", "EXTRA");
        assertThat(jdbc.queryForList("SELECT min_select FROM option_group WHERE menu_item_id=? ORDER BY sort_order",
                Integer.class, menuId)).containsExactly(1, 0);

        // MS-12 목록이 같은 모양으로 확장되어 있다.
        send(HttpMethod.GET, MENUS, owner, null, null, storeId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].menuId").value(menuId))
                .andExpect(jsonPath("$.data[0].price").value(4500))
                .andExpect(jsonPath("$.data[0].description").value("달콤한 라떼"))
                .andExpect(jsonPath("$.data[0].imageKey").value(key))
                .andExpect(jsonPath("$.data[0].imageUrl").value("https://cdn.test/" + key))
                .andExpect(jsonPath("$.data[0].categoryIds[0]").value(categoryId))
                .andExpect(jsonPath("$.data[0].optionGroups[0].required").value(true))
                .andExpect(jsonPath("$.data[0].optionGroups[0].maxSelect").value(1))
                .andExpect(jsonPath("$.data[0].optionGroups[0].options[1].priceDelta").value(500));
    }

    @Test
    void staffAssignedToTheStoreCanCreateAMenuToo() throws Exception {
        send(HttpMethod.POST, MENUS, staff, PROOF, menuBody("직원 등록", 3000), storeId)
                .andExpect(status().isCreated());
    }

    @Test
    void createdMenuAppearsToCustomersAndCanBeOrderedWithItsNewOptions() throws Exception {
        var body = obj("name", "고객용 라떼", "price", 4000, "categoryId", categoryId, "visible", true,
                "optionGroups", List.of(group("토핑", true, option("기본", 0), option("샷 추가", 500))));
        JsonNode created = data(ownerSend(HttpMethod.POST, MENUS, body, storeId).andExpect(status().isCreated()));
        long menuId = created.path("menuId").asLong();
        long largeId = created.at("/optionGroups/0/options/1/optionItemId").asLong();
        jdbc.update("UPDATE store SET status='OPEN' WHERE id=?", storeId);

        mvc.perform(get("/api/v1/stores/{storeId}/menus", storeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].menuId").value(menuId))
                .andExpect(jsonPath("$.data[0].basePrice").value(4000))
                .andExpect(jsonPath("$.data[0].hasOptions").value(true));
        mvc.perform(get("/api/v1/stores/{storeId}/menus/{menuId}", storeId, menuId).header("Authorization", customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.optionGroups[0].type").value("EXTRA"))
                .andExpect(jsonPath("$.data.optionGroups[0].required").value(true))
                .andExpect(jsonPath("$.data.optionGroups[0].options[1].priceDelta").value(500));
        mvc.perform(post("/api/v1/orders").header("Authorization", customer)
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("storeId", storeId, "withdrawalLimitAgreed", true,
                                "items", List.of(Map.of("menuId", menuId, "quantity", 1,
                                        "optionItemIds", List.of(largeId)))))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(4500));
    }

    @Test
    void hiddenMenuIsCreatedHiddenAndShownOnlyToStaff() throws Exception {
        var body = menuBody("숨김 메뉴", 3000);
        body.put("visible", false);
        long menuId = data(ownerSend(HttpMethod.POST, MENUS, body, storeId).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("HIDDEN"))).path("menuId").asLong();

        send(HttpMethod.GET, MENUS, owner, null, null, storeId)
                .andExpect(jsonPath("$.data[?(@.menuId==" + menuId + ")].status").value("HIDDEN"));
        mvc.perform(get("/api/v1/stores/{storeId}/menus", storeId)).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/v1/stores/{storeId}/menus/{menuId}", storeId, menuId).header("Authorization", customer))
                .andExpect(status().isNotFound());
    }

    @Test
    void createWithoutOptionalFieldsUsesDefaults() throws Exception {
        var body = obj("name", "단순 메뉴", "price", 1000, "categoryId", categoryId);
        ownerSend(HttpMethod.POST, MENUS, body, storeId)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.description").doesNotExist())
                .andExpect(jsonPath("$.data.imageKey").doesNotExist())
                .andExpect(jsonPath("$.data.imageUrl").doesNotExist())
                .andExpect(jsonPath("$.data.optionGroups").isEmpty());
    }

    @Test
    void aPriceOfOneWonIsTheLowestAcceptedPrice() throws Exception {
        ownerSend(HttpMethod.POST, MENUS, menuBody("1원 메뉴", 1), storeId)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.price").value(1));
        long menuId = createMenu("수정할 메뉴", 3000);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "수정할 메뉴", "price", 1), storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.price").value(1));
    }

    @Test
    void newMenusAreAppendedAfterTheExistingOnes() throws Exception {
        long first = createMenu("첫째", 1000);
        long second = createMenu("둘째", 1000);
        send(HttpMethod.GET, MENUS, owner, null, null, storeId)
                .andExpect(jsonPath("$.data[0].menuId").value(first))
                .andExpect(jsonPath("$.data[1].menuId").value(second));
    }

    static Stream<Arguments> invalidMenuBodies() {
        String longName = "가".repeat(51);
        String longDescription = "나".repeat(256);
        return Stream.of(
                invalid("이름 공백", "name", body -> body.put("name", "   ")),
                invalid("이름 51자", "name", body -> body.put("name", longName)),
                invalid("이름 없음", "name", body -> body.remove("name")),
                invalid("가격 음수", "price", body -> body.put("price", -1)),
                // PortOne이 0원 결제를 거절해서 0원 메뉴로는 주문을 끝낼 수 없다. 메뉴 가격은 1원 이상이어야 한다.
                invalid("가격 0원", "price", body -> body.put("price", 0)),
                invalid("가격 상한 초과", "price", body -> body.put("price", 1_000_000)),
                invalid("가격 없음", "price", body -> body.remove("price")),
                invalid("설명 256자", "description", body -> body.put("description", longDescription)),
                invalid("분류 없음", "categoryId", body -> body.remove("categoryId")),
                invalid("없는 분류", "categoryId", body -> body.put("categoryId", Long.MAX_VALUE)),
                invalid("사진 키 형식 오류", "imageKey", body -> body.put("imageKey", "not-a-key")),
                invalid("사진 키 경로 조작", "imageKey", body -> body.put("imageKey", "menus/1/../../x.jpg")),
                invalid("그룹 이름 공백", "optionGroups[0].name",
                        body -> body.put("optionGroups", List.of(group(" ", true, option("R", 0))))),
                invalid("그룹 필수 여부 없음", "optionGroups[0].required",
                        body -> body.put("optionGroups", List.of(obj("name", "사이즈", "options", List.of(option("R", 0)))))),
                invalid("그룹 옵션 없음", "optionGroups[0].options",
                        body -> body.put("optionGroups", List.of(group("사이즈", true)))),
                invalid("옵션 이름 중복(대소문자 무시)", "optionGroups[0].options",
                        body -> body.put("optionGroups", List.of(group("사이즈", true, option("R", 0), option("r", 100))))),
                invalid("옵션 이름 공백", "optionGroups[0].options[0].name",
                        body -> body.put("optionGroups", List.of(group("사이즈", true, option("", 0))))),
                invalid("옵션 추가금 음수", "optionGroups[0].options[0].priceDelta",
                        body -> body.put("optionGroups", List.of(group("사이즈", true, option("R", -100))))),
                invalid("옵션 추가금 상한 초과", "optionGroups[0].options[0].priceDelta",
                        body -> body.put("optionGroups", List.of(group("사이즈", true, option("R", 1_000_000))))),
                invalid("그룹 이름 중복", "optionGroups",
                        body -> body.put("optionGroups", List.of(group("사이즈", true, option("R", 0)),
                                group("사이즈", false, option("L", 0))))),
                invalid("그룹 11개", "optionGroups", body -> body.put("optionGroups",
                        java.util.stream.IntStream.range(0, 11).mapToObj(i -> group("그룹" + i, false, option("a", 0))).toList())),
                invalid("최대 선택이 옵션 수 초과", "optionGroups[0].maxSelect", body -> body.put("optionGroups",
                        List.of(obj("name", "토핑", "required", false, "maxSelect", 3,
                                "options", List.of(option("a", 0), option("b", 0)))))));
    }

    private static Arguments invalid(String label, String field, Consumer<Map<String, Object>> change) {
        return Arguments.of(label, field, change);
    }

    @ParameterizedTest(name = "생성 거절: {0}")
    @MethodSource("invalidMenuBodies")
    void createRejectsInvalidInputWithoutWriting(String label, String field, Consumer<Map<String, Object>> change)
            throws Exception {
        var body = menuBody("검증 메뉴", 3000);
        change.accept(body);
        ownerSend(HttpMethod.POST, MENUS, body, storeId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[?(@.field=='" + field + "')]").exists());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM menu_item WHERE store_id=?", Integer.class, storeId)).isZero();
    }

    @Test
    void createRejectsAnotherStoresCategoryAndPhotoKey() throws Exception {
        var otherCategory = menuBody("남의 분류", 1000);
        otherCategory.put("categoryId", otherStoreCategoryId);
        ownerSend(HttpMethod.POST, MENUS, otherCategory, storeId).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("categoryId"));
        var otherPhoto = menuBody("남의 사진", 1000);
        otherPhoto.put("imageKey", imageKey(otherStoreId));
        ownerSend(HttpMethod.POST, MENUS, otherPhoto, storeId).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("imageKey"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "null", "[]", "{\"name\":1}"})
    void createRejectsMalformedBodies(String body) throws Exception {
        send(HttpMethod.POST, MENUS, owner, PROOF, body, storeId)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
    }

    @Test
    void createRejectsADuplicateNameEvenWhenTheOccupantIsHidden() throws Exception {
        createMenu("라떼", 3000);
        ownerSend(HttpMethod.POST, MENUS, menuBody("라떼", 3500), storeId)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MN003"));
        long hidden = createMenu("숨김", 3000);
        jdbc.update("UPDATE menu_item SET status='HIDDEN' WHERE id=?", hidden);
        ownerSend(HttpMethod.POST, MENUS, menuBody("숨김", 3500), storeId)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MN003"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM menu_item WHERE store_id=?", Integer.class, storeId)).isEqualTo(2);
    }

    @Test
    void sameNameIsAllowedInAnotherStore() throws Exception {
        createMenu("공용 이름", 3000);
        var body = menuBody("공용 이름", 3000);
        body.put("categoryId", otherStoreCategoryId);
        ownerSend(HttpMethod.POST, MENUS, body, otherStoreId).andExpect(status().isCreated());
    }

    // ---- 수정 -------------------------------------------------------------------------------

    @Test
    void updateReplacesTheScalarFieldsAndKeepsSoldOutAndOptionsWhenGroupsAreAbsent() throws Exception {
        long menuId = fixtures.createMenuItem(storeId, "카페라떼", 2500, true);
        fixtures.linkMenuItemToCategory(menuId, categoryId);
        long group = fixtures.createOptionGroup(menuId, "사이즈", "SIZE", true, 1, 1);
        long option = fixtures.createOptionItem(group, "R", 0, true);
        jdbc.update("UPDATE menu_item SET sort_order=7 WHERE id=?", menuId);
        String key = imageKey(storeId);

        var body = obj("name", "카페라떼 2", "price", 3000, "description", "새 설명", "imageKey", key, "visible", false);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", body, storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.menuId").value(menuId))
                .andExpect(jsonPath("$.data.name").value("카페라떼 2"))
                .andExpect(jsonPath("$.data.status").value("HIDDEN"))
                .andExpect(jsonPath("$.data.soldOut").value(true))
                .andExpect(jsonPath("$.data.price").value(3000))
                .andExpect(jsonPath("$.data.imageKey").value(key))
                .andExpect(jsonPath("$.data.categoryIds[0]").value(categoryId))
                .andExpect(jsonPath("$.data.optionGroups[0].optionGroupId").value(group))
                .andExpect(jsonPath("$.data.optionGroups[0].options[0].optionItemId").value(option));
        assertThat(jdbc.queryForObject("SELECT sort_order FROM menu_item WHERE id=?", Integer.class, menuId)).isEqualTo(7);
    }

    @Test
    void updateKeepsTheStoredPhotoKeyEvenWhenItIsNotInTheUploadFormat() throws Exception {
        // QA 시드처럼 업로드 형식이 아닌 키가 저장된 메뉴도, 앱이 목록의 키를 그대로 다시 보내는 수정은 통과해야 한다.
        long menuId = createMenu("시드 사진 메뉴", 3000);
        jdbc.update("UPDATE menu_item SET image_key=? WHERE id=?", "seed/americano.jpg", menuId);

        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "시드 사진 메뉴", "price", 3500, "imageKey", "seed/americano.jpg", "visible", true),
                storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.price").value(3500))
                .andExpect(jsonPath("$.data.imageKey").value("seed/americano.jpg"));
        assertThat(jdbc.queryForObject("SELECT image_key FROM menu_item WHERE id=?", String.class, menuId))
                .isEqualTo("seed/americano.jpg");
    }

    @Test
    void aChangedPhotoKeyIsStillCheckedWhenTheStoredKeyIsNotInTheUploadFormat() throws Exception {
        long menuId = createMenu("키 교체 메뉴", 3000);
        jdbc.update("UPDATE menu_item SET image_key=? WHERE id=?", "seed/americano.jpg", menuId);

        for (String bad : List.of("seed/other.jpg", imageKey(otherStoreId), "menus/1/../../x.jpg")) {
            ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                    obj("name", "키 교체 메뉴", "price", 3000, "imageKey", bad, "visible", true), storeId, menuId)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("C001"))
                    .andExpect(jsonPath("$.errors[0].field").value("imageKey"));
        }
        String uploaded = imageKey(storeId);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "키 교체 메뉴", "price", 3000, "imageKey", uploaded, "visible", true), storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imageKey").value(uploaded));
    }

    @Test
    void aStoredPhotoKeyDoesNotLetAnotherMenuReuseAnUnuploadedKey() throws Exception {
        // 같은 키라도 "그 메뉴에 지금 저장된 키"일 때만 통과한다. 다른 메뉴로 옮겨 쓰는 건 새 키라서 검사한다.
        long seeded = createMenu("시드 메뉴", 3000);
        long other = createMenu("다른 메뉴", 3000);
        jdbc.update("UPDATE menu_item SET image_key=? WHERE id=?", "seed/americano.jpg", seeded);

        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "다른 메뉴", "price", 3000, "imageKey", "seed/americano.jpg", "visible", true), storeId, other)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("imageKey"));
    }

    @Test
    void updateWithoutImageKeyRemovesThePhotoAndWithoutDescriptionClearsIt() throws Exception {
        long menuId = createMenu("사진 메뉴", 3000);
        jdbc.update("UPDATE menu_item SET image_key=? WHERE id=?", imageKey(storeId), menuId);

        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "사진 메뉴", "price", 3000, "visible", true),
                storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imageKey").doesNotExist())
                .andExpect(jsonPath("$.data.imageUrl").doesNotExist())
                .andExpect(jsonPath("$.data.description").doesNotExist());
    }

    @Test
    void updateWithoutVisibleKeepsTheCurrentStatus() throws Exception {
        long menuId = createMenu("상태 유지", 3000);
        jdbc.update("UPDATE menu_item SET status='HIDDEN' WHERE id=?", menuId);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "상태 유지", "price", 3100), storeId, menuId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("HIDDEN"));
    }

    @Test
    void updateCategoryOnlyWhenTheRequestCarriesOne() throws Exception {
        long menuId = createMenu("분류 메뉴", 3000);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "분류 메뉴", "price", 3000), storeId, menuId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.categoryIds[0]").value(categoryId));

        fixtures.linkMenuItemToCategory(menuId, secondCategoryId);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "분류 메뉴", "price", 3000, "categoryId", secondCategoryId), storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categoryIds.length()").value(1))
                .andExpect(jsonPath("$.data.categoryIds[0]").value(secondCategoryId));
        assertThat(jdbc.queryForList("SELECT category_id FROM menu_item_category WHERE menu_item_id=?", Long.class, menuId))
                .containsExactly(secondCategoryId);

        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "분류 메뉴", "price", 3000, "categoryId", otherStoreCategoryId), storeId, menuId)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("categoryId"));
    }

    @Test
    void updateRenameCollisionIsRejectedButKeepingTheOwnNameIsFine() throws Exception {
        createMenu("A 메뉴", 3000);
        long menuId = createMenu("B 메뉴", 3000);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "A 메뉴", "price", 3000), storeId, menuId)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MN003"));
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", obj("name", "B 메뉴", "price", 3500), storeId, menuId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.price").value(3500));
        assertThat(jdbc.queryForObject("SELECT name FROM menu_item WHERE id=?", String.class, menuId)).isEqualTo("B 메뉴");
    }

    @ParameterizedTest(name = "수정 거절: {0}")
    @MethodSource("invalidMenuBodies")
    void updateRejectsInvalidInputWithoutWriting(String label, String field, Consumer<Map<String, Object>> change)
            throws Exception {
        if ("분류 없음".equals(label)) {
            return; // 수정에서는 분류를 생략할 수 있다(그대로 둔다).
        }
        long menuId = createMenu("원래 이름", 3000);
        var body = menuBody("검증 메뉴", 3100);
        change.accept(body);
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", body, storeId, menuId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[?(@.field=='" + field + "')]").exists());
        assertThat(jdbc.queryForMap("SELECT name, base_price FROM menu_item WHERE id=?", menuId))
                .containsEntry("name", "원래 이름").containsEntry("base_price", 3000);
    }

    // ---- 삭제 · 복구 ------------------------------------------------------------------------

    @Test
    void deleteHidesTheMenuEverywhereAndKeepsTheRow() throws Exception {
        long menuId = createMenu("지울 메뉴", 3000);

        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, menuId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("SUCCESS"));

        assertThat(jdbc.queryForObject("SELECT status FROM menu_item WHERE id=?", String.class, menuId)).isEqualTo("DELETED");
        send(HttpMethod.GET, MENUS, owner, null, null, storeId).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/v1/stores/{storeId}/menus", storeId)).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/v1/stores/{storeId}/menus/{menuId}", storeId, menuId).header("Authorization", customer))
                .andExpect(status().isNotFound());
        jdbc.update("UPDATE store SET status='OPEN' WHERE id=?", storeId);
        mvc.perform(post("/api/v1/orders").header("Authorization", customer)
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("storeId", storeId, "withdrawalLimitAgreed", true,
                                "items", List.of(Map.of("menuId", menuId, "quantity", 1))))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
        jdbc.update("UPDATE store SET status='CLOSED' WHERE id=?", storeId);
        // 품절 변경도 삭제된 메뉴에는 통하지 않는다.
        send(HttpMethod.PATCH, MENUS + "/{menuId}/sold-out", owner, null, Map.of("soldOut", true), storeId, menuId)
                .andExpect(status().isNotFound());
    }

    @Test
    void deletingTwiceOrDeletingAMissingMenuIsNotFound() throws Exception {
        long menuId = createMenu("두 번 지움", 3000);
        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, menuId).andExpect(status().isOk());
        for (long target : List.of(menuId, Long.MAX_VALUE)) {
            ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, target)
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
        }
    }

    @Test
    void deleteThenRestoreBringsBackTheSameMenuWithItsOptionsAndVisibility() throws Exception {
        var body = menuBody("복구 메뉴", 3300);
        body.put("optionGroups", List.of(group("사이즈", true, option("R", 0), option("L", 500))));
        JsonNode created = data(ownerSend(HttpMethod.POST, MENUS, body, storeId));
        long menuId = created.path("menuId").asLong();
        long groupId = created.at("/optionGroups/0/optionGroupId").asLong();

        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, menuId).andExpect(status().isOk());
        ownerSend(HttpMethod.POST, MENUS + "/{menuId}/restore", null, storeId, menuId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.menuId").value(menuId))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.price").value(3300))
                .andExpect(jsonPath("$.data.optionGroups[0].optionGroupId").value(groupId));
        mvc.perform(get("/api/v1/stores/{storeId}/menus", storeId))
                .andExpect(jsonPath("$.data[0].menuId").value(menuId));
    }

    @Test
    void restoreReturnsAHiddenMenuToHiddenNotToVisible() throws Exception {
        long menuId = createMenu("숨긴 채 삭제", 3000);
        jdbc.update("UPDATE menu_item SET status='HIDDEN' WHERE id=?", menuId);
        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, menuId).andExpect(status().isOk());
        ownerSend(HttpMethod.POST, MENUS + "/{menuId}/restore", null, storeId, menuId)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("HIDDEN"));
    }

    @Test
    void restoreOfAMenuThatIsNotDeletedIsAConflict() throws Exception {
        long menuId = createMenu("안 지움", 3000);
        ownerSend(HttpMethod.POST, MENUS + "/{menuId}/restore", null, storeId, menuId)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MN005"));
    }

    @Test
    void restoreFailsWhileAnotherActiveMenuUsesTheName() throws Exception {
        long old = createMenu("이름 재사용", 3000);
        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, old).andExpect(status().isOk());
        // 삭제된 이름은 풀리므로 같은 이름을 새로 만들 수 있다.
        long replacement = createMenu("이름 재사용", 3500);
        ownerSend(HttpMethod.POST, MENUS + "/{menuId}/restore", null, storeId, old)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MN003"));
        assertThat(jdbc.queryForObject("SELECT status FROM menu_item WHERE id=?", String.class, old)).isEqualTo("DELETED");
        assertThat(replacement).isNotEqualTo(old);
    }

    @Test
    void restoreAndUpdateOfMissingForeignOrDeletedMenusAreNotFound() throws Exception {
        long foreign = fixtures.createMenuItem(otherStoreId, "남의 메뉴", 1000, false);
        long deleted = createMenu("삭제됨", 3000);
        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, deleted).andExpect(status().isOk());
        for (long target : List.of(Long.MAX_VALUE, foreign)) {
            ownerSend(HttpMethod.POST, MENUS + "/{menuId}/restore", null, storeId, target)
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
            ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", menuBody("x", 1), storeId, target)
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
            ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, target)
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
        }
        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}", menuBody("삭제됨", 1), storeId, deleted)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MN001"));
        assertThat(jdbc.queryForObject("SELECT status FROM menu_item WHERE id=?", String.class, foreign)).isEqualTo("ACTIVE");
    }

    // ---- 지난 주문은 그대로 -------------------------------------------------------------------

    @Test
    void pastOrdersKeepTheirSnapshotWhenTheMenuIsRepricedRenamedAndDeleted() throws Exception {
        var body = menuBody("스냅샷 라떼", 4000);
        body.put("optionGroups", List.of(group("사이즈", true, option("R", 0), option("L", 500))));
        JsonNode created = data(ownerSend(HttpMethod.POST, MENUS, body, storeId));
        long menuId = created.path("menuId").asLong();
        long largeId = created.at("/optionGroups/0/options/1/optionItemId").asLong();
        long memberId = fixtures.createMember(schoolId, "buyer-" + unique + "@test.ac.kr", "ACTIVE");
        String buyer = authorization(new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null));
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        long lineId = fixtures.createOrderLine(orderId, menuId, "스냅샷 라떼", 4500, 1);
        fixtures.createOrderLineOption(lineId, largeId, "사이즈", "L");

        ownerSend(HttpMethod.PUT, MENUS + "/{menuId}",
                obj("name", "새 이름", "price", 9000, "visible", true,
                        "optionGroups", List.of(group("크기", true, option("대", 900)))), storeId, menuId)
                .andExpect(status().isOk());
        ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, menuId).andExpect(status().isOk());

        mvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", buyer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].menuName").value("스냅샷 라떼"))
                .andExpect(jsonPath("$.data.items[0].unitPrice").value(4500))
                .andExpect(jsonPath("$.data.items[0].options[0]").value("L"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_line WHERE id=? AND menu_item_id=?",
                Integer.class, lineId, menuId)).isEqualTo(1);
    }

    // ---- MS-12 확장 -------------------------------------------------------------------------

    @Test
    void staffListExposesEditableFieldsAndHidesDeletedMenusAndRetiredOptions() throws Exception {
        long menuId = fixtures.createMenuItem(storeId, "목록 메뉴", 4100, false);
        jdbc.update("UPDATE menu_item SET description='목록 설명', image_key=? WHERE id=?", imageKey(storeId), menuId);
        fixtures.linkMenuItemToCategory(menuId, categoryId);
        fixtures.linkMenuItemToCategory(menuId, secondCategoryId);
        long group = fixtures.createOptionGroup(menuId, "토핑", "EXTRA", false, 0, 2);
        fixtures.createOptionItem(group, "샷", 500, false);
        long retiredGroup = fixtures.createOptionGroup(menuId, "옛 그룹", "EXTRA", false, 0, 1);
        fixtures.createOptionItem(retiredGroup, "옛 옵션", 100, false);
        jdbc.update("UPDATE option_group SET deleted_at=UTC_TIMESTAMP(6) WHERE id=?", retiredGroup);
        long retiredOption = fixtures.createOptionItem(group, "옛 샷", 200, false);
        jdbc.update("UPDATE option_item SET deleted_at=UTC_TIMESTAMP(6) WHERE id=?", retiredOption);
        long gone = fixtures.createMenuItem(storeId, "지워진 메뉴", 1000, false);
        jdbc.update("UPDATE menu_item SET status='DELETED' WHERE id=?", gone);

        send(HttpMethod.GET, MENUS, owner, null, null, storeId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].price").value(4100))
                .andExpect(jsonPath("$.data[0].description").value("목록 설명"))
                .andExpect(jsonPath("$.data[0].categoryIds.length()").value(2))
                .andExpect(jsonPath("$.data[0].optionGroups.length()").value(1))
                .andExpect(jsonPath("$.data[0].optionGroups[0].required").value(false))
                .andExpect(jsonPath("$.data[0].optionGroups[0].maxSelect").value(2))
                .andExpect(jsonPath("$.data[0].optionGroups[0].options.length()").value(1))
                .andExpect(jsonPath("$.data[0].optionGroups[0].options[0].priceDelta").value(500));
    }

    // ---- 권한 · PIN · 영업 상태 -------------------------------------------------------------------

    private ResultActions callWrite(String action, long targetStore, long targetMenu, String auth, String proof)
            throws Exception {
        return switch (action) {
            case "create" -> send(HttpMethod.POST, MENUS, auth, proof, menuBody("권한 검사", 3000), targetStore);
            case "update" -> send(HttpMethod.PUT, MENUS + "/{menuId}", auth, proof, menuBody("권한 검사", 3000),
                    targetStore, targetMenu);
            case "delete" -> send(HttpMethod.DELETE, MENUS + "/{menuId}", auth, proof, null, targetStore, targetMenu);
            case "restore" -> send(HttpMethod.POST, MENUS + "/{menuId}/restore", auth, proof, null, targetStore, targetMenu);
            case "optionGroup" -> send(HttpMethod.POST, OPTION_GROUPS, auth, proof,
                    obj("group", group("시럽", false, option("바닐라", 300)), "menuIds", List.of(targetMenu)), targetStore);
            default -> throw new IllegalArgumentException(action);
        };
    }

    private long menuForAction(String action) throws Exception {
        long menuId = createMenu("권한 대상", 3000);
        if ("restore".equals(action)) {
            ownerSend(HttpMethod.DELETE, MENUS + "/{menuId}", null, storeId, menuId).andExpect(status().isOk());
        }
        return menuId;
    }

    private String statusOfMenu(long menuId) {
        return jdbc.queryForObject("SELECT status FROM menu_item WHERE id=?", String.class, menuId);
    }

    private long menuCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM menu_item WHERE store_id=?", Long.class, storeId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "update", "delete", "restore", "optionGroup"})
    void writesRequireAnAuthenticatedStaffOrOwner(String action) throws Exception {
        long menuId = menuForAction(action);
        callWrite(action, storeId, menuId, null, PROOF).andExpect(status().isUnauthorized());
        String admin = authorization(new AuthUser(ownerId, AuthUser.SubjectType.STAFF, AuthUser.Role.ADMIN, null, null));
        String wrongSubject = authorization(new AuthUser(ownerId, AuthUser.SubjectType.MEMBER, AuthUser.Role.OWNER, null, merchantId));
        for (String auth : List.of(customer, admin, wrongSubject)) {
            callWrite(action, storeId, menuId, auth, PROOF)
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("C003"));
        }
        assertThat(menuCount()).isEqualTo(1);
        assertThat(statusOfMenu(menuId)).isEqualTo("restore".equals(action) ? "DELETED" : "ACTIVE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "update", "delete", "restore", "optionGroup"})
    void otherMerchantsUnassignedStaffAndInactiveAccountsCannotWrite(String action) throws Exception {
        long menuId = menuForAction(action);
        callWrite(action, otherStoreId, menuId, staff, PROOF)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        long otherMerchant = fixtures.createMerchant(String.format("%010d", 5_000_000_000L + (unique.hashCode() & Integer.MAX_VALUE)),
                new BigDecimal("0.0300"));
        long outsiderId = fixtures.createStaffAccount(otherMerchant, "OWNER", "outsider-" + UUID.randomUUID(),
                "test-password", "다른 사장님", "ACTIVE");
        String outsider = authorization(new AuthUser(outsiderId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, otherMerchant));
        callWrite(action, storeId, menuId, outsider, PROOF)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        jdbc.update("UPDATE staff_account SET status='INACTIVE' WHERE id IN (?,?)", ownerId, staffId);
        for (String auth : List.of(owner, staff)) {
            callWrite(action, storeId, menuId, auth, PROOF)
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        }
        assertThat(statusOfMenu(menuId)).isEqualTo("restore".equals(action) ? "DELETED" : "ACTIVE");
        assertThat(menuCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "update", "delete", "restore", "optionGroup"})
    void unknownStoreIsNotFound(String action) throws Exception {
        callWrite(action, Long.MAX_VALUE, 1L, owner, PROOF)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ST001"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "update", "delete", "restore", "optionGroup"})
    void writesNeedAValidMenuWriteProof(String action) throws Exception {
        long menuId = menuForAction(action);
        long before = menuCount();
        clearInvocations(pin); // 준비 단계의 유효한 증명 호출은 세지 않는다.

        callWrite(action, storeId, menuId, owner, null)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN001"));
        callWrite(action, storeId, menuId, owner, "  ")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN001"));
        verify(pin, never()).requireProof(any(), anyLong(), any(), anyString());

        doThrow(new BusinessException(StorePinErrorCode.INVALID_PROOF))
                .when(pin).requireProof(any(AuthUser.class), anyLong(), any(), org.mockito.ArgumentMatchers.eq("expired-proof"));
        callWrite(action, storeId, menuId, owner, "expired-proof")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN001"));

        assertThat(menuCount()).isEqualTo(before);
        assertThat(statusOfMenu(menuId)).isEqualTo("restore".equals(action) ? "DELETED" : "ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM option_group WHERE menu_item_id=?", Integer.class, menuId)).isZero();

        callWrite(action, storeId, menuId, owner, PROOF).andExpect(status().is2xxSuccessful());
        verify(pin).requireProof(any(AuthUser.class), org.mockito.ArgumentMatchers.eq(storeId),
                org.mockito.ArgumentMatchers.eq(StorePinVerificationPort.Scope.MENU_WRITE),
                org.mockito.ArgumentMatchers.eq(PROOF));
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "update", "delete", "restore", "optionGroup"})
    void writesAreRefusedWhileTheStoreIsNotClosed(String action) throws Exception {
        long menuId = menuForAction(action);
        long before = menuCount();
        for (String storeStatus : List.of("OPEN", "PAUSED")) {
            jdbc.update("UPDATE store SET status=? WHERE id=?", storeStatus, storeId);
            callWrite(action, storeId, menuId, owner, PROOF)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MN004"))
                    .andExpect(jsonPath("$.message").value("마감한 뒤에 바꿀 수 있어요."));
        }
        assertThat(menuCount()).isEqualTo(before);
        assertThat(statusOfMenu(menuId)).isEqualTo("restore".equals(action) ? "DELETED" : "ACTIVE");
        jdbc.update("UPDATE store SET status='CLOSED' WHERE id=?", storeId);
        callWrite(action, storeId, menuId, owner, PROOF).andExpect(status().is2xxSuccessful());
    }

    @Test
    void soldOutChangesStillWorkWhileTheStoreIsOpen() throws Exception {
        long menuId = createMenu("영업 중 품절", 3000);
        jdbc.update("UPDATE store SET status='OPEN' WHERE id=?", storeId);
        send(HttpMethod.PATCH, MENUS + "/{menuId}/sold-out", owner, null, Map.of("soldOut", true), storeId, menuId)
                .andExpect(status().isOk());
    }

    @Test
    void openApiPublishesTheWriteEndpointsWithTheProofHeaderAndTheExtendedListShape() throws Exception {
        JsonNode docs = mapper.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        JsonNode paths = docs.path("paths");
        Map<String, String> operations = Map.of(
                "/api/v1/staff/stores/{storeId}/menus", "post",
                "/api/v1/staff/stores/{storeId}/menus/{menuId}", "put",
                "/api/v1/staff/stores/{storeId}/menus/{menuId}/restore", "post",
                "/api/v1/staff/stores/{storeId}/option-groups", "post");
        operations.forEach((path, method) -> {
            JsonNode operation = paths.path(path).path(method);
            assertThat(operation.isMissingNode()).as(method + " " + path).isFalse();
            assertThat(headerParameters(operation)).as(path + " 증명 헤더").contains("X-Store-Pin-Proof");
        });
        JsonNode delete = paths.path("/api/v1/staff/stores/{storeId}/menus/{menuId}").path("delete");
        assertThat(delete.isMissingNode()).isFalse();
        assertThat(headerParameters(delete)).contains("X-Store-Pin-Proof");

        JsonNode schemas = docs.path("components").path("schemas");
        assertThat(propertyNames(schemas.path("StaffMenuResponse")))
                .contains("price", "description", "imageKey", "imageUrl", "categoryIds", "optionGroups");
        assertThat(propertyNames(schemas.path("MenuWriteRequest")))
                .contains("name", "price", "description", "categoryId", "imageKey", "visible", "optionGroups");
        assertThat(propertyNames(schemas.path("OptionGroupCreateRequest"))).contains("group", "menuIds");
    }

    private List<String> headerParameters(JsonNode operation) {
        List<String> names = new java.util.ArrayList<>();
        operation.path("parameters").forEach(parameter -> {
            if ("header".equals(parameter.path("in").asText()) && parameter.path("required").asBoolean()) {
                names.add(parameter.path("name").asText());
            }
        });
        return names;
    }

    private List<String> propertyNames(JsonNode schema) {
        List<String> names = new java.util.ArrayList<>();
        schema.path("properties").fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    void concurrentCreatesOfTheSameNameLeaveExactlyOne() throws Exception {
        var statuses = new java.util.concurrent.ConcurrentLinkedQueue<Integer>();
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var tasks = List.of(owner, staff).stream().map(auth -> pool.submit(() -> {
                start.await();
                statuses.add(send(HttpMethod.POST, MENUS, auth, PROOF, menuBody("동시 생성", 3000), storeId)
                        .andReturn().getResponse().getStatus());
                return null;
            })).toList();
            start.countDown();
            for (var task : tasks) {
                task.get(15, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        assertThat(menuCount()).isEqualTo(1);
    }
}
