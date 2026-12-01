package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 구버전의 전용 수령방법 태그만 해석하고 자유 메모·기존 주문 데이터를 보존하는지 확인한다. */
class OrderLegacyFulfillmentCompatibilityIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtAccessTokenService tokens;

    private TestFixtures fixtures;
    private long schoolId;
    private long storeId;
    private long memberId;
    private long menuId;
    private String customer;
    private String staff;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("구수령방법호환-" + unique);
        long merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "구수령방법호환매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "legacy-pickup-" + unique + "@test.ac.kr", "ACTIVE");
        menuId = fixtures.createMenuItem(storeId, "아메리카노", 4000, false);
        customer = customerToken(memberId);
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "pickup-" + unique,
                "testPassword123!", "검증직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        staff = "Bearer " + tokens.encode(new AuthUser(staffId, AuthUser.SubjectType.STAFF,
                AuthUser.Role.STAFF, null, merchantId), Instant.now());
    }

    static Stream<Arguments> legacyTags() {
        return Stream.of(Arguments.of("[매장 섭취]", "DINE_IN"), Arguments.of("[테이크아웃]", "TAKEOUT"),
                Arguments.of(" \t[매장 섭취]\n ", "DINE_IN"), Arguments.of("\n[테이크아웃]\t", "TAKEOUT"));
    }

    @ParameterizedTest
    @MethodSource("legacyTags")
    void exactLegacyTagsFillOnlyTheDedicatedFieldAndReplayAsNewInput(String memo, String type) throws Exception {
        String key = UUID.randomUUID().toString();
        Map<String, Object> payload = body();
        payload.put("requestMemo", memo);
        MvcResult created = submit(key, payload, customer)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.fulfillmentType").value(type)).andReturn();
        long orderId = orderId(created);
        assertThat(jdbc.queryForObject("SELECT fulfillment_type FROM orders WHERE id=?", String.class, orderId))
                .isEqualTo(type);
        assertThat(jdbc.queryForObject("SELECT request_memo FROM orders WHERE id=?", String.class, orderId)).isNull();

        Map<String, Object> modern = body();
        modern.put("fulfillmentType", type);
        submit(key, modern, customer).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId)).andExpect(jsonPath("$.data.fulfillmentType").value(type));
        fixtures.promoteOrderStatus(orderId, "REQUESTED");
        assertReadPaths(orderId, type, memo.strip());
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("legacyTags")
    void explicitNullStillAcceptsTheExactLegacyTag(String memo, String type) throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", memo);
        payload.put("fulfillmentType", null);
        MvcResult result = submit(UUID.randomUUID().toString(), payload, customer)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.fulfillmentType").value(type)).andReturn();
        assertThat(jdbc.queryForObject("SELECT request_memo FROM orders WHERE id=?", String.class, orderId(result))).isNull();
    }

    @ParameterizedTest
    @MethodSource("legacyTags")
    void matchingExplicitAndLegacyValuesAreAccepted(String memo, String type) throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", memo);
        payload.put("fulfillmentType", type);
        submit(UUID.randomUUID().toString(), payload, customer)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.fulfillmentType").value(type));
    }

    @ParameterizedTest
    @MethodSource("legacyTags")
    void modernOrdersAcceptTheSameLegacyTagButRejectAChangedTag(String memo, String type) throws Exception {
        String key = UUID.randomUUID().toString();
        Map<String, Object> modern = body();
        modern.put("fulfillmentType", type);
        long orderId = orderId(submit(key, modern, customer).andExpect(status().isCreated()).andReturn());
        Map<String, Object> legacy = body();
        legacy.put("requestMemo", memo);
        submit(key, legacy, customer).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId))
                .andExpect(jsonPath("$.data.fulfillmentType").value(type));
        legacy.put("requestMemo", "DINE_IN".equals(type) ? "[테이크아웃]" : "[매장 섭취]");
        submit(key, legacy, customer).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD010"));
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("legacyTags")
    void conflictingExplicitAndLegacyValuesAreRejectedWithoutSaving(String memo, String type) throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", memo);
        payload.put("fulfillmentType", "DINE_IN".equals(type) ? "TAKEOUT" : "DINE_IN");
        submit(UUID.randomUUID().toString(), payload, customer).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("fulfillmentType"));
        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "DINE_IN ", "DELIVERY", "dine_in"})
    void invalidExplicitValueCannotBeRepairedByALegacyTag(String invalidType) throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", "[테이크아웃]");
        payload.put("fulfillmentType", invalidType);
        submit(UUID.randomUUID().toString(), payload, customer).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("fulfillmentType"));
        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "true", "123"})
    void legacyCompatibilityRequiresAStringOrNullJsonValue(String invalidJson) throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", json.readTree(invalidJson));
        submit(UUID.randomUUID().toString(), payload, customer).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("requestMemo"));
        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "true", "123"})
    void malformedExplicitJsonCannotUseLegacyFallback(String invalidJson) throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", "[테이크아웃]");
        payload.put("fulfillmentType", json.readTree(invalidJson));
        submit(UUID.randomUUID().toString(), payload, customer).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"자유 요청사항", "[테이크아웃] 추가 메모", "앞 [매장 섭취]", "[TAKEOUT]",
            "[테이크아웃][매장 섭취]", "", " "})
    void freeTextAndSubstringsNeverBecomeFulfillmentOrNewStoredMemo(String memo) throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", memo);
        MvcResult result = submit(UUID.randomUUID().toString(), payload, customer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fulfillmentType").doesNotExist()).andReturn();
        long orderId = orderId(result);
        assertThat(jdbc.queryForObject("SELECT request_memo FROM orders WHERE id=?", String.class, orderId)).isNull();
        assertThat(jdbc.queryForObject("SELECT fulfillment_type FROM orders WHERE id=?", String.class, orderId)).isNull();
    }

    @Test
    void nullMemoKeepsUnspecifiedFulfillmentAndDoesNotPublishTheCompatibilityField() throws Exception {
        Map<String, Object> payload = body();
        payload.put("requestMemo", null);
        payload.put("fulfillmentType", null);
        submit(UUID.randomUUID().toString(), payload, customer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fulfillmentType").doesNotExist())
                .andExpect(jsonPath("$.data.requestMemo").doesNotExist());
        MvcResult result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        JsonNode properties = json.readTree(result.getResponse().getContentAsString())
                .path("components").path("schemas").path("OrderCreateRequest").path("properties");
        assertThat(properties.has("fulfillmentType")).isTrue();
        assertThat(properties.has("requestMemo")).isFalse();
        assertThat(properties.has("legacyRequestMemo")).isFalse();
    }

    @ParameterizedTest
    @MethodSource("legacyTags")
    void oldTagOrdersReplayWithOldNewAndOmittedInputsWithoutChangingStoredData(String memo, String type) throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = oldOrder(key, memo);
        Map<String, Object> before = storedLegacyRow(orderId);
        Map<String, Object> legacy = body();
        legacy.put("requestMemo", memo.strip());
        Map<String, Object> modern = body();
        modern.put("fulfillmentType", type);
        Map<String, Object> explicitNull = body();
        explicitNull.put("requestMemo", null);
        explicitNull.put("fulfillmentType", null);
        for (Map<String, Object> replay : List.of(legacy, modern, body(), explicitNull)) {
            submit(key, replay, customer).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.orderId").value(orderId))
                    .andExpect(jsonPath("$.data.fulfillmentType").value(type))
                    .andExpect(jsonPath("$.data.requestMemo").doesNotExist());
        }
        assertReadPaths(orderId, type, memo.strip());
        assertThat(storedLegacyRow(orderId)).isEqualTo(before);
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("legacyTags")
    void changingAnOldTagsFulfillmentStillConflictsForBothInputFormats(String memo, String type) throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = oldOrder(key, memo);
        Map<String, Object> before = storedLegacyRow(orderId);
        Map<String, Object> legacy = body();
        legacy.put("requestMemo", "DINE_IN".equals(type) ? "[테이크아웃]" : "[매장 섭취]");
        Map<String, Object> modern = body();
        modern.put("fulfillmentType", "DINE_IN".equals(type) ? "TAKEOUT" : "DINE_IN");
        for (Map<String, Object> replay : List.of(legacy, modern)) {
            submit(key, replay, customer).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD010"));
        }
        assertThat(storedLegacyRow(orderId)).isEqualTo(before);
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @Test
    void oldTagCompatibilityDoesNotAllowChangedMenusQuantitiesOrOptions() throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = oldOrder(key, "[테이크아웃]");
        Map<String, Object> before = storedLegacyRow(orderId);
        long differentMenu = fixtures.createMenuItem(storeId, "카페라떼", 5000, false);
        for (Map<String, Object> item : List.of(
                Map.<String, Object>of("menuId", menuId, "quantity", 2, "optionItemIds", List.of()),
                Map.<String, Object>of("menuId", differentMenu, "quantity", 1, "optionItemIds", List.of()),
                Map.<String, Object>of("menuId", menuId, "quantity", 1, "optionItemIds", List.of(Long.MAX_VALUE)))) {
            Map<String, Object> replay = body();
            replay.put("items", List.of(item));
            replay.put("fulfillmentType", "TAKEOUT");
            submit(key, replay, customer).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD010"));
        }
        assertThat(storedLegacyRow(orderId)).isEqualTo(before);
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @Test
    void arbitraryOldMemoDoesNotAllowAddingFulfillmentByTagOrExposePrivateText() throws Exception {
        String privateMemo = "합성 개인정보 예시 user@example.test / [테이크아웃] 요청";
        String key = UUID.randomUUID().toString();
        long orderId = oldOrder(key, privateMemo);
        Map<String, Object> before = storedLegacyRow(orderId);
        assertReadPaths(orderId, null, privateMemo);
        Map<String, Object> replay = body();
        replay.put("requestMemo", "[테이크아웃]");
        submit(key, replay, customer).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OD010"));
        assertThat(storedLegacyRow(orderId)).isEqualTo(before);
    }

    @Test
    void freePrivateMemoIsDiscardedEvenWhenExplicitFulfillmentIsValid() throws Exception {
        String privateMemo = "합성 개인정보 예시 user@example.test / [테이크아웃] 요청";
        Map<String, Object> payload = body();
        payload.put("requestMemo", privateMemo);
        payload.put("fulfillmentType", "DINE_IN");
        MvcResult result = submit(UUID.randomUUID().toString(), payload, customer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fulfillmentType").value("DINE_IN")).andReturn();
        long orderId = orderId(result);
        fixtures.promoteOrderStatus(orderId, "REQUESTED");
        assertReadPaths(orderId, "DINE_IN", privateMemo);
        assertThat(jdbc.queryForObject("SELECT request_memo FROM orders WHERE id=?", String.class, orderId)).isNull();
    }

    @Test
    void identicalKeysNeverReuseOrExposeAnotherCustomersLegacyOrder() throws Exception {
        String key = UUID.randomUUID().toString();
        long oldOrderId = oldOrder(key, "[테이크아웃]");
        long otherMember = fixtures.createMember(schoolId, UUID.randomUUID() + "@test.ac.kr", "ACTIVE");
        String otherCustomer = customerToken(otherMember);
        Map<String, Object> payload = body();
        payload.put("requestMemo", "[매장 섭취]");
        MvcResult result = submit(key, payload, otherCustomer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fulfillmentType").value("DINE_IN")).andReturn();
        assertThat(orderId(result)).isNotEqualTo(oldOrderId);
        mvc.perform(get("/api/v1/orders/{orderId}", oldOrderId).header("Authorization", otherCustomer))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("OD005"));
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
        assertThat(fixtures.countOrdersByMember(otherMember)).isEqualTo(1);
    }

    private long oldOrder(String key, String memo) throws Exception {
        long orderId = orderId(submit(key, body(), customer).andExpect(status().isCreated()).andReturn());
        fixtures.promoteOrderStatus(orderId, "REQUESTED");
        String canonical = storeId + "|" + menuId + ":1:|" + memo + "|true";
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        jdbc.update("UPDATE orders SET request_memo=?,request_hash=?,fulfillment_type=NULL WHERE id=?", memo, hash, orderId);
        return orderId;
    }

    private Map<String, Object> storedLegacyRow(long orderId) {
        return jdbc.queryForMap("SELECT request_memo,request_hash,fulfillment_type,updated_at FROM orders WHERE id=?", orderId);
    }

    private Map<String, Object> body() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("storeId", storeId);
        body.put("items", List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of())));
        body.put("withdrawalLimitAgreed", true);
        return body;
    }

    private ResultActions submit(String key, Map<String, Object> body, String authorization) throws Exception {
        return mvc.perform(post("/api/v1/orders").header("Authorization", authorization)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private long orderId(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString()).path("data").path("orderId").asLong();
    }

    private String customerToken(long id) {
        return "Bearer " + tokens.encode(new AuthUser(id, AuthUser.SubjectType.MEMBER,
                AuthUser.Role.CUSTOMER, schoolId, null), Instant.now());
    }

    private void assertReadPaths(long orderId, String expectedType, String hiddenMemo) throws Exception {
        for (String route : List.of("/api/v1/orders/" + orderId, "/api/v1/staff/orders/" + orderId,
                "/api/v1/staff/stores/" + storeId + "/orders/active", "/api/v1/staff/stores/" + storeId + "/orders")) {
            MvcResult result = mvc.perform(get(route).header("Authorization", route.startsWith("/api/v1/staff/") ? staff : customer))
                    .andExpect(status().isOk()).andReturn();
            String response = result.getResponse().getContentAsString();
            JsonNode data = json.readTree(response).path("data");
            JsonNode order = data.has("orders") ? findOrder(data.path("orders"), orderId) : data;
            assertThat(order.has("requestMemo")).isFalse();
            assertThat(order.has("legacyRequestMemo")).isFalse();
            assertThat(response).doesNotContain(hiddenMemo);
            if (expectedType == null) {
                assertThat(order.has("fulfillmentType")).isFalse();
            } else {
                assertThat(order.path("fulfillmentType").asText()).isEqualTo(expectedType);
            }
        }
    }

    private JsonNode findOrder(JsonNode orders, long id) {
        for (JsonNode order : orders) {
            if (order.path("orderId").asLong() == id) return order;
        }
        throw new AssertionError("응답에서 검증 주문을 찾을 수 없다: " + id);
    }
}
