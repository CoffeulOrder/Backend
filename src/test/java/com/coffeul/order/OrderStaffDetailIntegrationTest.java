package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 직원 주문 상세의 저장값 매핑과 매장·계정 권한 경계를 실제 MySQL에서 검증한다. */
class OrderStaffDetailIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;

    private TestFixtures fixtures;
    private long schoolId;
    private long merchantId;
    private long storeId;
    private long otherStoreId;
    private long memberId;
    private long menuId;
    private long latteId;
    private long sizeOptionId;
    private long iceOptionId;
    private long staffId;
    private long ownerId;
    private String staff;
    private String owner;
    private Instant base;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("직원 상세-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "상세 테스트 매장", "OPEN");
        otherStoreId = fixtures.createStore(merchantId, schoolId, "같은 사업자 다른 매장", "OPEN");
        memberId = fixtures.createMember(schoolId, unique + "@test.ac.kr", "ACTIVE");
        jdbc.update("UPDATE member SET name=? WHERE id=?", "Kim민섭", memberId);
        menuId = fixtures.createMenuItem(storeId, "아메리카노", 4000, false);
        latteId = fixtures.createMenuItem(storeId, "카페라떼", 2500, false);
        long sizeGroup = fixtures.createOptionGroup(menuId, "사이즈", "SIZE", true, 1, 1);
        sizeOptionId = fixtures.createOptionItem(sizeGroup, "L", 1000, false);
        long temperatureGroup = fixtures.createOptionGroup(menuId, "온도", "TEMPERATURE", true, 1, 1);
        iceOptionId = fixtures.createOptionItem(temperatureGroup, "ICE", 0, true);
        staffId = fixtures.createStaffAccount(merchantId, "STAFF", "detail-staff-" + unique,
                "testPassword123!", "상세 직원", "ACTIVE");
        ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "detail-owner-" + unique,
                "testPassword123!", "상세 사장님", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        staff = staffToken(staffId, merchantId, AuthUser.Role.STAFF);
        owner = staffToken(ownerId, merchantId, AuthUser.Role.OWNER);
        base = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.SECONDS);
    }

    @Test
    void assignedStaffReadsAllSnapshotLinesAndTimelineWithoutRequestMemo() throws Exception {
        long orderId = snapshotOrder("COMPLETED");
        jdbc.update("UPDATE orders SET accepted_at=?,making_at=?,ready_at=?,completed_at=?,request_memo=?,"
                        + "fulfillment_type='TAKEOUT' WHERE id=?",
                base.plusSeconds(60), base.plusSeconds(90), base.plusSeconds(180), base.plusSeconds(240),
                "보존해야 하는 과거 요청사항", orderId);
        jdbc.update("UPDATE menu_item SET name='현재 메뉴명',base_price=9000 WHERE id=?", menuId);
        jdbc.update("UPDATE option_item SET name='현재 XL',price_delta=7000 WHERE id=?", sizeOptionId);

        detail(orderId, staff)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(orderId))
                .andExpect(jsonPath("$.data.orderCode").isNotEmpty())
                .andExpect(jsonPath("$.data.storeId").value(storeId))
                .andExpect(jsonPath("$.data.customerName").value("Kim민섭"))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.fulfillmentType").value("TAKEOUT"))
                .andExpect(jsonPath("$.data.pickupNo").isNumber())
                .andExpect(jsonPath("$.data.subtotalAmount").value(12500))
                .andExpect(jsonPath("$.data.discountAmount").value(500))
                .andExpect(jsonPath("$.data.totalAmount").value(12000))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].menuId").value(menuId))
                .andExpect(jsonPath("$.data.items[0].menuName").value("주문시점 아메리카노"))
                .andExpect(jsonPath("$.data.items[0].unitPrice").value(5000))
                .andExpect(jsonPath("$.data.items[0].quantity").value(2))
                .andExpect(jsonPath("$.data.items[0].lineAmount").value(10000))
                .andExpect(jsonPath("$.data.items[0].options[0]").value("주문시점 L"))
                .andExpect(jsonPath("$.data.items[0].options[1]").value("주문시점 ICE"))
                .andExpect(jsonPath("$.data.items[0].optionDetails[0].optionItemId").value(sizeOptionId))
                .andExpect(jsonPath("$.data.items[0].optionDetails[0].groupName").value("주문시점 사이즈"))
                .andExpect(jsonPath("$.data.items[0].optionDetails[0].name").value("주문시점 L"))
                .andExpect(jsonPath("$.data.items[0].optionDetails[0].priceDelta").value(1000))
                .andExpect(jsonPath("$.data.items[0].optionDetails[1].optionItemId").value(iceOptionId))
                .andExpect(jsonPath("$.data.items[0].optionDetails[1].priceDelta").value(0))
                .andExpect(jsonPath("$.data.items[1].menuId").value(latteId))
                .andExpect(jsonPath("$.data.items[1].menuName").value("주문시점 카페라떼"))
                .andExpect(jsonPath("$.data.items[1].unitPrice").value(2500))
                .andExpect(jsonPath("$.data.items[1].lineAmount").value(2500))
                .andExpect(jsonPath("$.data.items[1].options").isEmpty())
                .andExpect(jsonPath("$.data.items[1].optionDetails").isEmpty())
                .andExpect(jsonPath("$.data.timeline.placedAt").value(kst(base)))
                .andExpect(jsonPath("$.data.timeline.acceptedAt").value(kst(base.plusSeconds(60))))
                .andExpect(jsonPath("$.data.timeline.makingAt").value(kst(base.plusSeconds(90))))
                .andExpect(jsonPath("$.data.timeline.readyAt").value(kst(base.plusSeconds(180))))
                .andExpect(jsonPath("$.data.timeline.completedAt").value(kst(base.plusSeconds(240))))
                .andExpect(jsonPath("$.data.timeline.canceledAt").doesNotExist())
                .andExpect(jsonPath("$.data.serverTime").isNotEmpty())
                .andExpect(jsonPath("$.data.requestMemo").doesNotExist())
                .andExpect(jsonPath("$.data.refundStatus").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT request_memo FROM orders WHERE id=?", String.class, orderId))
                .isEqualTo("보존해야 하는 과거 요청사항");
    }

    @Test
    void historyUsesEventTimeThenIdAndDoesNotMixAnotherOrder() throws Exception {
        long orderId = snapshotOrder("COMPLETED");
        insertHistory(orderId, "READY", "COMPLETED", "STAFF", "수령 확인", base.plusSeconds(240));
        insertHistory(orderId, "REQUESTED", "ACCEPTED", "STAFF", "직원 수락", base.plusSeconds(60));
        insertHistory(orderId, "ACCEPTED", "MAKING", "STAFF", "제조 시작", base.plusSeconds(60));
        insertHistory(orderId, "PENDING_PAYMENT", "REQUESTED", "SYSTEM", "결제 확정", base);
        long unrelatedOrder = fixtures.createOrder(memberId, storeId, schoolId, "CANCELED");
        insertHistory(unrelatedOrder, "REQUESTED", "CANCELED", "CUSTOMER", "다른 주문 이력", base);

        detail(orderId, staff)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.history.length()").value(4))
                .andExpect(jsonPath("$.data.history[0].fromStatus").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.data.history[0].toStatus").value("REQUESTED"))
                .andExpect(jsonPath("$.data.history[0].actorType").value("SYSTEM"))
                .andExpect(jsonPath("$.data.history[0].reason").value("결제 확정"))
                .andExpect(jsonPath("$.data.history[0].createdAt").value(kst(base)))
                .andExpect(jsonPath("$.data.history[1].toStatus").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.history[2].toStatus").value("MAKING"))
                .andExpect(jsonPath("$.data.history[3].toStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.history[3].actorType").value("STAFF"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "SUCCEEDED", "FAILED"})
    void rejectedOrderPreservesRefundOutcomeAndRejectionReason(String refundStatus) throws Exception {
        long orderId = snapshotOrder("REJECTED");
        jdbc.update("UPDATE orders SET reject_reason_code='STORE_BUSY',reject_reason_detail=?,rejected_at=? WHERE id=?",
                "현재 주문이 많아요", base.plusSeconds(30), orderId);
        insertRefund(orderId, refundStatus);

        detail(orderId, staff)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.rejectReason").value("STORE_BUSY"))
                .andExpect(jsonPath("$.data.rejectReasonDetail").value("현재 주문이 많아요"))
                .andExpect(jsonPath("$.data.refundStatus").value(refundStatus))
                .andExpect(jsonPath("$.data.timeline.rejectedAt").value(kst(base.plusSeconds(30))));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_cancel c JOIN payment p ON p.id=c.payment_id "
                + "WHERE p.order_id=?", Integer.class, orderId)).isEqualTo(1);
    }

    @Test
    void ownerCanReadTheirOtherStoreWithoutStaffAssignment() throws Exception {
        long orderId = fixtures.createOrder(memberId, otherStoreId, schoolId, "REQUESTED");
        detail(orderId, owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.storeId").value(otherStoreId));
    }

    @Test
    void staffCannotReadUnassignedStoreEvenWithSameMerchant() throws Exception {
        long orderId = fixtures.createOrder(memberId, otherStoreId, schoolId, "REQUESTED");
        detail(orderId, staff).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @Test
    void ownerCannotReadAnotherMerchantOrder() throws Exception {
        long foreignMerchant = fixtures.createMerchant(String.format("%010d", UUID.randomUUID().hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        long foreignStore = fixtures.createStore(foreignMerchant, schoolId, "다른 사업자 매장", "OPEN");
        long orderId = fixtures.createOrder(memberId, foreignStore, schoolId, "REQUESTED");
        detail(orderId, owner).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"STAFF", "OWNER"})
    void inactiveStaffAccountCannotUsePreviouslyIssuedToken(String role) throws Exception {
        long orderId = snapshotOrder("REQUESTED");
        long accountId = "STAFF".equals(role) ? staffId : ownerId;
        jdbc.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", accountId);
        detail(orderId, "STAFF".equals(role) ? staff : owner)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @Test
    void staleRoleAndMerchantClaimsCannotGrantAccess() throws Exception {
        long orderId = snapshotOrder("REQUESTED");
        jdbc.update("UPDATE staff_account SET role='OWNER' WHERE id=?", staffId);
        detail(orderId, staff).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        jdbc.update("UPDATE staff_account SET role='STAFF' WHERE id=?", staffId);
        long differentMerchant = fixtures.createMerchant(String.format("%010d", UUID.randomUUID().hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        detail(orderId, staffToken(staffId, differentMerchant, AuthUser.Role.STAFF))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @Test
    void customerAndUnauthenticatedRequestsCannotReadStaffDetails() throws Exception {
        long orderId = snapshotOrder("REQUESTED");
        String customer = "Bearer " + tokens.encode(new AuthUser(memberId, AuthUser.SubjectType.MEMBER,
                AuthUser.Role.CUSTOMER, schoolId, null), Instant.now());
        detail(orderId, customer).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("C003"));
        mvc.perform(get("/api/v1/staff/orders/{orderId}", orderId))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("C002"));
    }

    @Test
    void missingOrderReturnsOrderNotFound() throws Exception {
        detail(Long.MAX_VALUE, staff).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("OD005"));
    }

    @Test
    void invalidOrderIdReturnsValidationError() throws Exception {
        mvc.perform(get("/api/v1/staff/orders/not-a-number").header("Authorization", staff))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING_PAYMENT", "EXPIRED"})
    void unpaidOrdersAreNotExposedByStaffDetails(String orderStatus) throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, orderStatus);
        detail(orderId, staff).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("OD005"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "ACCEPTED", "MAKING", "READY", "COMPLETED", "CANCELED", "REJECTED"})
    void allPlacedOrderStatesRemainAvailableWithoutInventedHistory(String orderStatus) throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, orderStatus);
        detail(orderId, staff)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(orderStatus))
                .andExpect(jsonPath("$.data.history").isEmpty())
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    private long snapshotOrder(String orderStatus) {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, orderStatus);
        fixtures.setOrderTimes(orderId, base, base);
        long firstLine = fixtures.createOrderLine(orderId, menuId, "주문시점 아메리카노", 5000, 2);
        jdbc.update("UPDATE order_line SET base_price_snapshot=4000 WHERE id=?", firstLine);
        long sizeSnapshot = fixtures.createOrderLineOption(firstLine, sizeOptionId, "주문시점 사이즈", "주문시점 L");
        jdbc.update("UPDATE order_line_option SET price_delta_snapshot=1000 WHERE id=?", sizeSnapshot);
        fixtures.createOrderLineOption(firstLine, iceOptionId, "주문시점 온도", "주문시점 ICE");
        fixtures.createOrderLine(orderId, latteId, "주문시점 카페라떼", 2500, 1);
        jdbc.update("UPDATE orders SET subtotal_amount=12500,discount_amount=500,total_amount=12000 WHERE id=?", orderId);
        return orderId;
    }

    private void insertHistory(long orderId, String fromStatus, String toStatus, String actorType, String reason, Instant at) {
        jdbc.update("INSERT INTO order_status_history (order_id,from_status,to_status,actor_type,actor_id,reason,created_at) "
                        + "VALUES (?,?,?,?,?,?,?)", orderId, fromStatus, toStatus, actorType,
                "STAFF".equals(actorType) ? staffId : null, reason, at);
    }

    private void insertRefund(long orderId, String refundStatus) {
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref) "
                + "VALUES (?,'FAKE','fake_detail_test_client','fake://detail-test-only')", merchantId);
        Long merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id=?", Long.class, merchantId);
        String paymentReference = "detail-test-" + UUID.randomUUID();
        jdbc.update("INSERT INTO payment (order_id,store_id,merchant_pg_id,pg_provider,attempt_no,pg_order_id,payment_key,"
                        + "amount,status,approved_at,confirm_idempotency_key) VALUES (?,?,?,'FAKE',1,?,?,12000,'APPROVED',?,?)",
                orderId, storeId, merchantPgId, paymentReference, "fake-approved-" + UUID.randomUUID(), base,
                UUID.randomUUID().toString());
        Long paymentId = jdbc.queryForObject("SELECT id FROM payment WHERE order_id=?", Long.class, orderId);
        jdbc.update("INSERT INTO payment_cancel (payment_id,cancel_amount,cancel_reason,requested_by_type,status,"
                        + "idempotency_key,succeeded_at) VALUES (?,12000,'직원 상세 테스트','STAFF',?,?,?)",
                paymentId, refundStatus, UUID.randomUUID().toString(), "SUCCEEDED".equals(refundStatus) ? base.plusSeconds(60) : null);
    }

    private String staffToken(long id, long merchant, AuthUser.Role role) {
        return "Bearer " + tokens.encode(new AuthUser(id, AuthUser.SubjectType.STAFF, role, null, merchant), Instant.now());
    }

    private ResultActions detail(long orderId, String authorization) throws Exception {
        return mvc.perform(get("/api/v1/staff/orders/{orderId}", orderId).header("Authorization", authorization));
    }

    private String kst(Instant at) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.atZone(ZoneId.of("Asia/Seoul")).toOffsetDateTime());
    }
}
