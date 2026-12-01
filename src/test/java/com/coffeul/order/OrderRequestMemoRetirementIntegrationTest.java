package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 요청사항 폐기 후 신규 저장·응답과 기존 주문의 멱등 재전송 호환을 검증한다. */
class OrderRequestMemoRetirementIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtAccessTokenService accessTokens;

    private TestFixtures fixtures;
    private long memberId;
    private long storeId;
    private long menuId;
    private String customerAuth;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbcTemplate);
        String unique = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("요청사항폐기-" + unique);
        long merchantId = fixtures.createMerchant(
                String.format("%010d", unique.hashCode() & 0x7fffffff), new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "요청사항검증매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "memo-" + unique + "@test.ac.kr", "ACTIVE");
        menuId = fixtures.createMenuItem(storeId, "아메리카노", 4000, false);
        customerAuth = "Bearer " + accessTokens.encode(new AuthUser(memberId,
                AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null), Instant.now());
    }

    @Test
    void ignoresLegacyInputWithoutPersistingOrReturningIt() throws Exception {
        long orderId = createOrder(UUID.randomUUID().toString(), "구버전 요청사항", 1);

        assertThat(jdbcTemplate.queryForObject("SELECT request_memo FROM orders WHERE id = ?",
                String.class, orderId)).isNull();
        mockMvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestMemo").doesNotExist())
                .andExpect(jsonPath("$.data.totalAmount").value(4000));
    }

    @Test
    void changingOnlyRetiredMemoReplaysTheSameOrder() throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = createOrder(key, "처음 요청사항", 1);

        mockMvc.perform(post("/api/v1/orders").header("Authorization", customerAuth)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody("바뀐 요청사항", 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId));
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @Test
    void replaysLegacyStoredHashWithoutRequiringRetiredInput() throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = createOrder(key, null, 1);
        String legacyMemo = "과거 저장 메모";
        jdbcTemplate.update("UPDATE orders SET request_memo = ?, request_hash = ? WHERE id = ?",
                legacyMemo, legacyHash(legacyMemo), orderId);

        mockMvc.perform(post("/api/v1/orders").header("Authorization", customerAuth)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(null, 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId));
        mockMvc.perform(get("/api/v1/orders/{orderId}", orderId).header("Authorization", customerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestMemo").doesNotExist());
        assertThat(jdbcTemplate.queryForObject("SELECT request_memo FROM orders WHERE id = ?",
                String.class, orderId)).isEqualTo(legacyMemo);
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
    }

    @Test
    void legacyHashStillRejectsChangesToBillableItems() throws Exception {
        String key = UUID.randomUUID().toString();
        long orderId = createOrder(key, null, 1);
        jdbcTemplate.update("UPDATE orders SET request_memo = ?, request_hash = ? WHERE id = ?",
                "과거 저장 메모", legacyHash("과거 저장 메모"), orderId);

        mockMvc.perform(post("/api/v1/orders").header("Authorization", customerAuth)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody("새 메모", 2)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OD010"));
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT total_amount FROM orders WHERE id = ?",
                Integer.class, orderId)).isEqualTo(4000);
    }

    @Test
    void removedMemoIsAbsentFromPublishedRequestAndDetailSchemas() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn();
        var schemas = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("components").path("schemas");
        assertThat(schemas.has("OrderCreateRequest")).isTrue();
        assertThat(schemas.has("OrderDetailResponse")).isTrue();
        assertThat(schemas.path("OrderCreateRequest").path("properties").has("requestMemo")).isFalse();
        assertThat(schemas.path("OrderDetailResponse").path("properties").has("requestMemo")).isFalse();
    }

    private long createOrder(String key, String memo, int quantity) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/orders").header("Authorization", customerAuth)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody(memo, quantity)))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("orderId").asLong();
    }

    private String requestBody(String memo, int quantity) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("storeId", storeId);
        body.put("items", List.of(Map.of("menuId", menuId, "quantity", quantity, "optionItemIds", List.of())));
        body.put("withdrawalLimitAgreed", true);
        if (memo != null) {
            body.put("requestMemo", memo);
        }
        return objectMapper.writeValueAsString(body);
    }

    private String legacyHash(String memo) throws Exception {
        String canonical = storeId + "|" + menuId + ":1:|" + memo + "|true";
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8)));
    }
}
