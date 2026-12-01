package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.member.api.MemberNameApi;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** MS-20(진행 중 주문 목록 · 폴링) · MS-21(날짜별 주문 내역) 엔드투엔드 검증. */
class OrderStaffBoardIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JwtAccessTokenService jwtAccessTokenService;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @MockitoSpyBean
    private MemberNameApi memberNameApi;

    private TestFixtures fixtures;
    private long schoolId;
    private long merchantId;
    private long storeId;
    private long memberId;
    private long menuItemId;
    private long sizeLOptionId;
    private long staffId;
    private String staffAuthHeader;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbcTemplate);
        String unique = UUID.randomUUID().toString().substring(0, 8);
        schoolId = fixtures.createSchool("테스트대학교-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & 0x7fffffff),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "테스트매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "member-" + unique + "@test.ac.kr", "ACTIVE");

        menuItemId = fixtures.createMenuItem(storeId, "아메리카노", 4000, false);
        long sizeGroupId = fixtures.createOptionGroup(menuItemId, "사이즈", "SIZE", true, 1, 1);
        fixtures.createOptionItem(sizeGroupId, "R", 0, true);
        sizeLOptionId = fixtures.createOptionItem(sizeGroupId, "L", 1000, false);

        staffId = fixtures.createStaffAccount(merchantId, "STAFF", "staff-" + unique, "pw1234!!", "테스트직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        staffAuthHeader = "Bearer " + jwtAccessTokenService.encode(
                new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId), Instant.now());
    }

    /** MS-16으로 실제 order_line · order_line_option을 만든 뒤 원하는 상태로 승격한다. */
    private long createOrderWithLines(String status) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "storeId", storeId,
                "items", List.of(Map.of("menuId", menuItemId, "quantity", 2, "optionItemIds", List.of(sizeLOptionId))),
                "withdrawalLimitAgreed", true));
        MvcResult result = mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", "Bearer " + jwtAccessTokenService.encode(
                                new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null), Instant.now()))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        long orderId = objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("orderId").asLong();
        fixtures.promoteOrderStatus(orderId, status);
        return orderId;
    }

    @Test
    void 진행중_주문목록에_메뉴와_옵션과_경과시간이_담긴다() throws Exception {
        long orderId = createOrderWithLines("REQUESTED");

        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.serverTime").exists())
                .andExpect(jsonPath("$.data.orders.length()").value(1))
                .andExpect(jsonPath("$.data.orders[0].orderId").value(orderId))
                .andExpect(jsonPath("$.data.orders[0].status").value("REQUESTED"))
                .andExpect(jsonPath("$.data.orders[0].items[0].menuName").value("아메리카노"))
                .andExpect(jsonPath("$.data.orders[0].items[0].options[0]").value("L"))
                .andExpect(jsonPath("$.data.orders[0].items[0].quantity").value(2))
                .andExpect(jsonPath("$.data.orders[0].elapsedSeconds").exists());
    }

    @Test
    void 완료_취소_거절된_주문은_진행중_목록에_안_나온다() throws Exception {
        fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        fixtures.createOrder(memberId, storeId, schoolId, "CANCELED");
        fixtures.createOrder(memberId, storeId, schoolId, "REJECTED");
        fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT");
        long requestedId = fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");

        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders.length()").value(1))
                .andExpect(jsonPath("$.data.orders[0].orderId").value(requestedId));
    }

    @Test
    void 다른_매장_직원이면_진행중_목록도_403이다() throws Exception {
        long otherMerchantId = fixtures.createMerchant(
                String.format("%010d", UUID.randomUUID().toString().hashCode() & 0x7fffffff), new BigDecimal("0.0300"));
        long otherStaffId = fixtures.createStaffAccount(otherMerchantId, "STAFF", "other-" + UUID.randomUUID(),
                "pw1234!!", "다른매장직원", "ACTIVE");
        String otherStaffAuth = "Bearer " + jwtAccessTokenService.encode(
                new AuthUser(otherStaffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, otherMerchantId), Instant.now());

        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", otherStaffAuth))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @Test
    void 날짜별_내역을_상태별_건수와_함께_돌려준다() throws Exception {
        fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        fixtures.createOrder(memberId, storeId, schoolId, "CANCELED");
        fixtures.createOrder(memberId, storeId, schoolId, "REJECTED");
        fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");
        fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT"); // business_date 없음 — 내역에 안 잡혀야 함

        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId).header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.completed").value(1))
                .andExpect(jsonPath("$.data.summary.canceled").value(1))
                .andExpect(jsonPath("$.data.summary.rejected").value(1))
                .andExpect(jsonPath("$.data.summary.inProgress").value(1))
                .andExpect(jsonPath("$.data.orders.length()").value(4));
    }

    @Test
    void 날짜_형식이_잘못되면_400이다() throws Exception {
        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId)
                        .header("Authorization", staffAuthHeader)
                        .param("date", "2026/13/40"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
    }

    @Test
    void activeOrdersKeepCustomerNamesTimesAndAmountsSeparate() throws Exception {
        Instant acceptedAt = Instant.now().minusSeconds(420).truncatedTo(ChronoUnit.SECONDS);
        Instant readyAt = acceptedAt.plusSeconds(60);
        jdbcTemplate.update("UPDATE member SET name=? WHERE id=?", "김첫손님", memberId);
        long otherMember = fixtures.createMember(schoolId, UUID.randomUUID() + "@test.ac.kr", "ACTIVE");
        jdbcTemplate.update("UPDATE member SET name=? WHERE id=?", "Lee두번째", otherMember);
        long firstOrder = fixtures.createOrder(memberId, storeId, schoolId, "ACCEPTED");
        long secondOrder = fixtures.createOrder(otherMember, storeId, schoolId, "READY");
        fixtures.setOrderTimes(firstOrder, acceptedAt.minusSeconds(20), acceptedAt.minusSeconds(20));
        fixtures.setOrderTimes(secondOrder, acceptedAt.minusSeconds(10), acceptedAt.minusSeconds(10));
        jdbcTemplate.update("UPDATE orders SET accepted_at=?,fulfillment_type='DINE_IN' WHERE id=?", acceptedAt, firstOrder);
        jdbcTemplate.update("UPDATE orders SET accepted_at=?,ready_at=?,subtotal_amount=6500,total_amount=6500,"
                        + "fulfillment_type='TAKEOUT' WHERE id=?",
                acceptedAt, readyAt, secondOrder);

        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders/active", storeId).header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[0].orderId").value(firstOrder))
                .andExpect(jsonPath("$.data.orders[0].customerName").value("김첫손님"))
                .andExpect(jsonPath("$.data.orders[0].acceptedAt").value(kst(acceptedAt)))
                .andExpect(jsonPath("$.data.orders[0].readyAt").doesNotExist())
                .andExpect(jsonPath("$.data.orders[0].totalAmount").value(4000))
                .andExpect(jsonPath("$.data.orders[0].fulfillmentType").value("DINE_IN"))
                .andExpect(jsonPath("$.data.orders[1].orderId").value(secondOrder))
                .andExpect(jsonPath("$.data.orders[1].customerName").value("Lee두번째"))
                .andExpect(jsonPath("$.data.orders[1].acceptedAt").value(kst(acceptedAt)))
                .andExpect(jsonPath("$.data.orders[1].readyAt").value(kst(readyAt)))
                .andExpect(jsonPath("$.data.orders[1].totalAmount").value(6500))
                .andExpect(jsonPath("$.data.orders[1].fulfillmentType").value("TAKEOUT"))
                .andExpect(jsonPath("$.data.orders[*].requestMemo").isEmpty());
    }

    @Test
    void historyKeepsCustomersAndOrderSnapshotsSeparate() throws Exception {
        jdbcTemplate.update("UPDATE member SET name=? WHERE id=?", "첫번째고객", memberId);
        long secondMember = fixtures.createMember(schoolId, UUID.randomUUID() + "@test.ac.kr", "ACTIVE");
        jdbcTemplate.update("UPDATE member SET name=? WHERE id=?", "두번째고객", secondMember);
        long firstOrder = createSnapshotOrder(memberId, "COMPLETED", "첫주문");
        long secondOrder = fixtures.createOrder(secondMember, storeId, schoolId, "CANCELED");
        fixtures.createOrderLine(secondOrder, menuItemId, "두번째주문메뉴", 4000, 1);
        jdbcTemplate.update("UPDATE menu_item SET name='바뀐 메뉴명',base_price=9000 WHERE id=?", menuItemId);
        jdbcTemplate.update("UPDATE option_item SET name='현재는 XL',price_delta=7000 WHERE id=?", sizeLOptionId);

        MvcResult result = mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId)
                        .header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[*].customerName", containsInAnyOrder("첫번째고객", "두번째고객")))
                .andReturn();
        var orders = objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("orders");
        var first = java.util.stream.StreamSupport.stream(orders.spliterator(), false)
                .filter(order -> order.path("orderId").asLong() == firstOrder).findFirst().orElseThrow();
        var second = java.util.stream.StreamSupport.stream(orders.spliterator(), false)
                .filter(order -> order.path("orderId").asLong() == secondOrder).findFirst().orElseThrow();
        assertThat(first.path("customerName").asText()).isEqualTo("첫번째고객");
        assertThat(first.path("items").size()).isEqualTo(2);
        assertThat(first.at("/items/0/menuName").asText()).isEqualTo("첫주문 아메리카노");
        assertThat(first.at("/items/0/options/0").asText()).isEqualTo("주문시점 L");
        assertThat(first.at("/items/0/unitPrice").asInt()).isEqualTo(5000);
        assertThat(first.at("/items/0/quantity").asInt()).isEqualTo(2);
        assertThat(first.at("/items/0/lineAmount").asInt()).isEqualTo(10000);
        assertThat(first.at("/items/1/menuName").asText()).isEqualTo("첫주문 라떼");
        assertThat(first.at("/items/1/options").isEmpty()).isTrue();
        assertThat(first.path("totalAmount").asInt()).isEqualTo(12500);
        assertThat(first.path("fulfillmentType").asText()).isEqualTo("DINE_IN");
        assertThat(second.path("customerName").asText()).isEqualTo("두번째고객");
        assertThat(second.path("items").size()).isEqualTo(1);
        assertThat(second.at("/items/0/menuName").asText()).isEqualTo("두번째주문메뉴");
        assertThat(first.has("requestMemo")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "CANCELED", "REJECTED"})
    void historyUsesActualTerminalTimeAsProcessedAt(String orderStatus) throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, orderStatus);
        Instant placedAt = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.SECONDS);
        Instant processedAt = placedAt.plusSeconds(240);
        fixtures.setOrderTimes(orderId, placedAt, placedAt);
        switch (orderStatus) {
            case "COMPLETED" -> jdbcTemplate.update("UPDATE orders SET completed_at=? WHERE id=?", processedAt, orderId);
            case "CANCELED" -> fixtures.setOrderEventTime(orderId, "canceled_at", processedAt);
            case "REJECTED" -> jdbcTemplate.update("UPDATE orders SET rejected_at=?,reject_reason_code='STORE_BUSY',"
                    + "reject_reason_detail='주문량이 많아요' WHERE id=?", processedAt, orderId);
            default -> throw new IllegalArgumentException("지원하지 않는 테스트 상태: " + orderStatus);
        }
        var response = mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId)
                        .header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[0].orderId").value(orderId))
                .andExpect(jsonPath("$.data.orders[0].placedAt").value(kst(placedAt)))
                .andExpect(jsonPath("$.data.orders[0].processedAt").value(kst(processedAt)));
        if ("REJECTED".equals(orderStatus)) {
            response.andExpect(jsonPath("$.data.orders[0].rejectReason").value("STORE_BUSY"))
                    .andExpect(jsonPath("$.data.orders[0].rejectReasonDetail").value("주문량이 많아요"))
                    .andExpect(jsonPath("$.data.orders[0].rejectedAt").value(kst(processedAt)));
        }
    }

    @Test
    void inProgressHistoryDoesNotInventProcessedAt() throws Exception {
        fixtures.createOrder(memberId, storeId, schoolId, "READY");
        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders", storeId).header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[0].processedAt").doesNotExist())
                .andExpect(jsonPath("$.data.orders[0].rejectReason").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/active", ""})
    void boardsRejectInactiveAndStaleRoleTokensBeforeReturningCustomerNames(String suffix) throws Exception {
        createSnapshotOrder(memberId, "READY", "권한확인");
        jdbcTemplate.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", staffId);
        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders" + suffix, storeId)
                        .header("Authorization", staffAuthHeader))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        jdbcTemplate.update("UPDATE staff_account SET status='ACTIVE',role='OWNER' WHERE id=?", staffId);
        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders" + suffix, storeId)
                        .header("Authorization", staffAuthHeader))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/active", ""})
    void boardsRespectAssignmentAndAllowTheActiveMerchantOwner(String suffix) throws Exception {
        createSnapshotOrder(memberId, "READY", "매장격리");
        jdbcTemplate.update("DELETE FROM staff_store WHERE staff_account_id=?", staffId);
        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders" + suffix, storeId)
                        .header("Authorization", staffAuthHeader))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        long ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "owner-" + UUID.randomUUID(),
                "testPassword123!", "검증사장님", "ACTIVE");
        String ownerAuth = "Bearer " + jwtAccessTokenService.encode(
                new AuthUser(ownerId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId), Instant.now());
        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders" + suffix, storeId).header("Authorization", ownerAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders.length()").value(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/active", ""})
    void boardQueriesStayBoundedWhenOrdersAndLinesGrow(String suffix) throws Exception {
        createSnapshotOrder(memberId, "READY", "기준");
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean originallyEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long initialQueries = queryCountForBoard(statistics, suffix, 1);
            for (int i = 0; i < 11; i++) {
                long customer = fixtures.createMember(schoolId, UUID.randomUUID() + "@test.ac.kr", "ACTIVE");
                createSnapshotOrder(customer, "READY", "추가" + i);
            }
            long expandedQueries = queryCountForBoard(statistics, suffix, 12);
            assertThat(expandedQueries).as("주문 12건·항목 24건 조회는 고정된 배치 쿼리를 사용해야 한다")
                    .isLessThanOrEqualTo(initialQueries + 2).isLessThanOrEqualTo(12);
        } finally {
            statistics.setStatisticsEnabled(originallyEnabled);
        }
    }

    private long queryCountForBoard(Statistics statistics, String suffix, int count) throws Exception {
        statistics.clear();
        clearInvocations(memberNameApi);
        mockMvc.perform(get("/api/v1/staff/stores/{storeId}/orders" + suffix, storeId)
                        .header("Authorization", staffAuthHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders.length()").value(count))
                .andExpect(jsonPath("$.data.orders[0].items.length()").value(2));
        verify(memberNameApi, times(1)).findNamesByIds(argThat(memberIds -> memberIds.size() == count));
        long queryCount = statistics.getPrepareStatementCount();
        assertThat(queryCount).as("Hibernate 조회 계측이 실제 요청에서 활성화되어야 한다").isPositive();
        return queryCount;
    }

    private long createSnapshotOrder(long customer, String orderStatus, String label) {
        long orderId = fixtures.createOrder(customer, storeId, schoolId, orderStatus);
        long firstLine = fixtures.createOrderLine(orderId, menuItemId, label + " 아메리카노", 5000, 2);
        jdbcTemplate.update("UPDATE order_line SET base_price_snapshot=4000 WHERE id=?", firstLine);
        long option = fixtures.createOrderLineOption(firstLine, sizeLOptionId, "주문시점 사이즈", "주문시점 L");
        jdbcTemplate.update("UPDATE order_line_option SET price_delta_snapshot=1000 WHERE id=?", option);
        fixtures.createOrderLine(orderId, menuItemId, label + " 라떼", 2500, 1);
        jdbcTemplate.update("UPDATE orders SET subtotal_amount=12500,total_amount=12500,fulfillment_type='DINE_IN' WHERE id=?", orderId);
        return orderId;
    }

    private String kst(Instant at) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.atZone(ZoneId.of("Asia/Seoul")).toOffsetDateTime());
    }
}
