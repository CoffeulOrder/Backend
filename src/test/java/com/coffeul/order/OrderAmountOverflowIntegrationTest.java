package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.payment.api.PaymentPreparationApi;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 결제 금액 무결성 — 줄 금액·합계가 int 범위를 넘으면 조용히 감겨서(wrap) 작은 값으로 결제가 열리면 안 된다.
 * 감김을 막지 못하면 주문이 만들어지거나(양수로 감긴 경우) DB CHECK 위반 500이 난다(음수로 감긴 경우).
 * 어느 쪽이든 OD012(400)로 거절하고 주문·결제 시도가 하나도 남지 않아야 한다.
 */
class OrderAmountOverflowIntegrationTest extends AbstractIntegrationTest {

    private static final String AMOUNT_TOO_LARGE_CODE = "OD012";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JwtAccessTokenService jwtAccessTokenService;
    @MockitoSpyBean
    private PaymentPreparationApi paymentPreparation;

    private TestFixtures fixtures;
    private long schoolId;
    private long storeId;
    private long memberId;
    private String customerAuthHeader;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbcTemplate);
        String unique = UUID.randomUUID().toString().substring(0, 8);
        schoolId = fixtures.createSchool("오버플로대학교-" + unique);
        long merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & 0x7fffffff),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "오버플로매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "member-" + unique + "@test.ac.kr", "ACTIVE");
        customerAuthHeader = "Bearer " + jwtAccessTokenService.encode(
                new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null),
                Instant.now());
    }

    @Test
    void 줄마다는_int_안이어도_합계가_int를_넘으면_거절한다() throws Exception {
        // Codex 시나리오: 기본가와 옵션 10개가 각각 999,999원 → 1개 10,999,989원, 20개 줄 219,999,780원(int 안).
        // 20줄 합계 4,399,995,600원은 int를 넘어 105,028,304원으로 감긴다.
        long menuId = fixtures.createMenuItem(storeId, "고가메뉴", 999_999, false);
        long groupId = fixtures.createOptionGroup(menuId, "추가", "EXTRA", true, 10, 10);
        List<Long> optionIds = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            optionIds.add(fixtures.createOptionItem(groupId, "옵션" + i, 999_999, false));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            items.add(Map.of("menuId", menuId, "quantity", 20, "optionItemIds", optionIds));
        }

        expectAmountTooLarge(order(items));
    }

    @Test
    void 한_줄의_단가_곱하기_수량이_int를_넘으면_거절한다() throws Exception {
        // 단가 1,500,000,000 × 2 = 3,000,000,000 → 감기면 음수(−1,294,967,296).
        long menuId = fixtures.createMenuItem(storeId, "초고가메뉴", 1_500_000_000, false);

        expectAmountTooLarge(order(List.of(Map.of("menuId", menuId, "quantity", 2, "optionItemIds", List.of()))));
    }

    @Test
    void 기본가와_옵션_추가금을_더한_단가가_int를_넘으면_거절한다() throws Exception {
        // 2,000,000,000 + 500,000,000 = 2,500,000,000 → 감기면 음수.
        long menuId = fixtures.createMenuItem(storeId, "기본가큰메뉴", 2_000_000_000, false);
        long groupId = fixtures.createOptionGroup(menuId, "사이즈", "SIZE", true, 1, 1);
        long optionId = fixtures.createOptionItem(groupId, "L", 500_000_000, false);

        expectAmountTooLarge(order(List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of(optionId)))));
    }

    @Test
    void 선택한_옵션_추가금_합계가_int를_넘으면_거절한다() throws Exception {
        // 1,500,000,000 + 1,500,000,000 = 3,000,000,000 → 감기면 음수.
        long menuId = fixtures.createMenuItem(storeId, "옵션만큰메뉴", 0, false);
        long groupId = fixtures.createOptionGroup(menuId, "추가", "EXTRA", true, 2, 2);
        long first = fixtures.createOptionItem(groupId, "A", 1_500_000_000, false);
        long second = fixtures.createOptionItem(groupId, "B", 1_500_000_000, false);

        expectAmountTooLarge(order(List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of(first, second)))));
    }

    @Test
    void 합계가_int_최대값_바로_위면_거절하고_정확히_최대값이면_통과한다() throws Exception {
        // 경계: 1,073,741,824 × 2 = 2,147,483,648(= Integer.MAX_VALUE + 1) 은 거절, 2,147,483,647 × 1 은 통과.
        long overMenuId = fixtures.createMenuItem(storeId, "경계초과메뉴", 1_073_741_824, false);
        expectAmountTooLarge(order(List.of(Map.of("menuId", overMenuId, "quantity", 2, "optionItemIds", List.of()))));

        long maxMenuId = fixtures.createMenuItem(storeId, "경계최대메뉴", Integer.MAX_VALUE, false);
        order(List.of(Map.of("menuId", maxMenuId, "quantity", 1, "optionItemIds", List.of())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(Integer.MAX_VALUE));
        assertThat(fixtures.countOrdersByMember(memberId)).isEqualTo(1);
        // 양성 대조: 정상 주문은 실제로 이 포트를 부르므로, 거절 쪽 never() 단언이 빈 검사가 아님을 보인다.
        verify(paymentPreparation).prepareFirstAttempt(any(), any(), any(), eq(Integer.MAX_VALUE));
    }

    private ResultActions order(List<Map<String, Object>> items) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "storeId", storeId,
                "items", items,
                "withdrawalLimitAgreed", true));
        return mockMvc.perform(post("/api/v1/orders")
                .header("Authorization", customerAuthHeader)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private void expectAmountTooLarge(ResultActions result) throws Exception {
        result.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(AMOUNT_TOO_LARGE_CODE))
                .andExpect(jsonPath("$.message").value("주문 금액이 너무 커요. 메뉴나 수량을 줄여주세요."));
        assertThat(fixtures.countOrdersByMember(memberId)).isZero();
        // 기본 가짜 게이트웨이는 결제 행을 만들지 않아 행 수만으로는 안 보인다 — 결제 준비 포트를 직접 확인한다.
        verify(paymentPreparation, never()).prepareFirstAttempt(any(), any(), any(), anyInt());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM `payment` p JOIN `orders` o ON o.id = p.order_id WHERE o.member_id = ?",
                Integer.class, memberId)).isZero();
    }
}
