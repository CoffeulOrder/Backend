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

/** 수령방법의 저장·조회와 기존 주문 및 멱등 재요청의 호환을 실제 MySQL에서 검증한다. */
class OrderFulfillmentIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtAccessTokenService accessTokens;

    private TestFixtures fixtures;
    private long schoolId;
    private long memberId;
    private long storeId;
    private long menuId;
    private String customerAuth;
    private String staffAuth;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbcTemplate);
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("수령방법검증-" + unique);
        long merchantId = fixtures.createMerchant(
                String.format("%010d", unique.hashCode() & 0x7fffffff), new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "수령방법검증매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "fulfillment-" + unique + "@test.ac.kr", "ACTIVE");
        menuId = fixtures.createMenuItem(storeId, "아메리카노", 4000, false);
        customerAuth = "Bearer " + accessTokens.encode(new AuthUser(memberId,
                AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null), Instant.now());
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "fulfillment-" + unique,
                "pw1234!!", "수령방법검증직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        staffAuth = "Bearer " + accessTokens.encode(new AuthUser(staffId,
                AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId), Instant.now());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DINE_IN", "TAKEOUT"})
    void storesAndReturnsSelectedFulfillmentType(String fulfillmentType) throws Exception {
        MvcResult result = submit(UUID.randomUUID().toString(), fulfillmentType, true)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fulfillmentType").value(fulfillmentType))
                .andReturn();
        long orderId = orderId(result);

        assertThat(storedFulfillmentType(orderId)).isEqualTo(fulfillmentType);
        mockMvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fulfillmentType").value(fulfillmentType));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void omittedAndNullFulfillmentKeepLegacyHashAndReplayEachOther(boolean includeNull) throws Exception {
        String key = UUID.randomUUID().toString();
        MvcResult result = submit(key, null, includeNull)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fulfillmentType").doesNotExist())
                .andReturn();
        long orderId = orderId(result);
        String originalHash = jdbcTemplate.queryForObject(
                "SELECT request_hash FROM orders WHERE id = ?", String.class, orderId);

        assertThat(storedFulfillmentType(orderId)).isNull();
        assertThat(originalHash).isEqualTo(legacyHash(null));
        submit(key, null, !includeNull)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId))
                .andExpect(jsonPath("$.data.fulfillmentType").doesNotExist());
        mockMvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fulfillmentType").doesNotExist());
        assertThat(storedFulfillmentType(orderId)).isNull();
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT request_hash FROM orders WHERE id = ?",
                String.class, orderId)).isEqualTo(originalHash);
    }

    @Test
    void legacyStoredMemoHashReplaysWithoutInventingFulfillment() throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = createOrder(key, null, false);
        String legacyMemo = "과거에 저장한 요청사항";
        String originalHash = legacyHash(legacyMemo);
        jdbcTemplate.update("UPDATE orders SET request_memo = ?, request_hash = ? WHERE id = ?",
                legacyMemo, originalHash, orderId);

        submit(key, null, true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId))
                .andExpect(jsonPath("$.data.fulfillmentType").doesNotExist());

        assertThat(storedFulfillmentType(orderId)).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT request_hash FROM orders WHERE id = ?",
                String.class, orderId)).isEqualTo(originalHash);
        assertThat(jdbcTemplate.queryForObject("SELECT request_memo FROM orders WHERE id = ?",
                String.class, orderId)).isEqualTo(legacyMemo);
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "DELIVERY", "dine_in"})
    void rejectsUnsupportedFulfillmentWithFieldErrorWithoutCreatingOrder(String fulfillmentType) throws Exception {
        submit(UUID.randomUUID().toString(), fulfillmentType, true)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("fulfillmentType"));

        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "{\"type\":\"DINE_IN\"}"})
    void rejectsObjectAndArrayFulfillmentAsClientErrors(String invalidValue) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("storeId", storeId);
        body.put("items", List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of())));
        body.put("withdrawalLimitAgreed", true);
        body.put("fulfillmentType", objectMapper.readTree(invalidValue));

        mockMvc.perform(post("/api/v1/orders").header("Authorization", customerAuth)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
    }

    @Test
    void rejectsBrokenJsonBeforeCreatingOrder() throws Exception {
        mockMvc.perform(post("/api/v1/orders").header("Authorization", customerAuth)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"fulfillmentType\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DINE_IN", "TAKEOUT"})
    void sameFulfillmentAndIdempotencyKeyReplayTheOriginalOrder(String fulfillmentType) throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = createOrder(key, fulfillmentType, true);

        submit(key, fulfillmentType, true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId))
                .andExpect(jsonPath("$.data.fulfillmentType").value(fulfillmentType));

        assertThat(storedFulfillmentType(orderId)).isEqualTo(fulfillmentType);
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("changedFulfillmentTypes")
    void changingFulfillmentWithSameIdempotencyKeyIsRejected(String originalType, String changedType)
            throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = createOrder(key, originalType, originalType != null);

        submit(key, changedType, true)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OD010"));

        assertThat(storedFulfillmentType(orderId)).isEqualTo(originalType);
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    static Stream<Arguments> changedFulfillmentTypes() {
        return Stream.of(
                Arguments.of("DINE_IN", "TAKEOUT"),
                Arguments.of("TAKEOUT", "DINE_IN"),
                Arguments.of(null, "DINE_IN"),
                Arguments.of("DINE_IN", null),
                Arguments.of("TAKEOUT", null));
    }

    @Test
    void legacyMemoHashFallbackDoesNotAllowAddingFulfillmentOnReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = createOrder(key, null, false);
        String legacyMemo = "과거 요청사항";
        jdbcTemplate.update("UPDATE orders SET request_memo = ?, request_hash = ? WHERE id = ?",
                legacyMemo, legacyHash(legacyMemo), orderId);

        submit(key, "TAKEOUT", true)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OD010"));

        assertThat(storedFulfillmentType(orderId)).isNull();
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @Test
    void staffActiveHistoryAndDetailKeepFulfillmentSeparateAndPreserveLegacyNull() throws Exception {
        long dineInOrderId = createOrder(UUID.randomUUID().toString(), "DINE_IN", true);
        long takeoutOrderId = createOrder(UUID.randomUUID().toString(), "TAKEOUT", true);
        fixtures.promoteOrderStatus(dineInOrderId, "REQUESTED");
        fixtures.promoteOrderStatus(takeoutOrderId, "REQUESTED");
        // 과거 주문처럼 수령방법 컬럼을 지정하지 않은 행을 그대로 읽어야 한다.
        long legacyOrderId = fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");
        fixtures.createOrderLine(legacyOrderId, menuId, "아메리카노", 4000, 1);

        for (String route : List.of("/api/v1/staff/stores/{storeId}/orders/active",
                "/api/v1/staff/stores/{storeId}/orders")) {
            JsonNode orders = staffData(route, storeId).path("orders");
            assertThat(orders.size()).isEqualTo(3);
            assertFulfillmentType(findOrder(orders, dineInOrderId), "DINE_IN");
            assertFulfillmentType(findOrder(orders, takeoutOrderId), "TAKEOUT");
            assertFulfillmentType(findOrder(orders, legacyOrderId), null);
        }

        assertFulfillmentType(staffData("/api/v1/staff/orders/{orderId}", dineInOrderId), "DINE_IN");
        assertFulfillmentType(staffData("/api/v1/staff/orders/{orderId}", takeoutOrderId), "TAKEOUT");
        assertFulfillmentType(staffData("/api/v1/staff/orders/{orderId}", legacyOrderId), null);
        mockMvc.perform(get("/api/v1/orders/{orderId}", legacyOrderId).header("Authorization", customerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fulfillmentType").doesNotExist());
        assertThat(storedFulfillmentType(legacyOrderId)).isNull();
    }

    private ResultActions submit(String key, String fulfillmentType, boolean includeFulfillment) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("storeId", storeId);
        body.put("items", List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of())));
        body.put("withdrawalLimitAgreed", true);
        if (includeFulfillment) {
            body.put("fulfillmentType", fulfillmentType);
        }
        return mockMvc.perform(post("/api/v1/orders").header("Authorization", customerAuth)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private long createOrder(String key, String fulfillmentType, boolean includeFulfillment) throws Exception {
        return orderId(submit(key, fulfillmentType, includeFulfillment)
                .andExpect(status().isCreated()).andReturn());
    }

    private long orderId(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("orderId").asLong();
    }

    private String storedFulfillmentType(long orderId) {
        return jdbcTemplate.queryForObject("SELECT fulfillment_type FROM orders WHERE id = ?",
                String.class, orderId);
    }

    private JsonNode staffData(String route, Object... arguments) throws Exception {
        MvcResult result = mockMvc.perform(get(route, arguments).header("Authorization", staffAuth))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private JsonNode findOrder(JsonNode orders, long orderId) {
        for (JsonNode order : orders) {
            if (order.path("orderId").asLong() == orderId) {
                return order;
            }
        }
        throw new AssertionError("응답에서 주문을 찾을 수 없다: " + orderId);
    }

    private void assertFulfillmentType(JsonNode order, String fulfillmentType) {
        if (fulfillmentType == null) {
            assertThat(order.has("fulfillmentType")).isFalse();
        } else {
            assertThat(order.path("fulfillmentType").asText()).isEqualTo(fulfillmentType);
        }
    }

    private String legacyHash(String memo) throws Exception {
        String canonical = storeId + "|" + menuId + ":1:|" + (memo == null ? "" : memo) + "|true";
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8)));
    }
}
