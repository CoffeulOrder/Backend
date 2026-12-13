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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderReceiptIntegrationTest extends AbstractIntegrationTest {

    private static final String RECEIPT_PATH = "/api/v1/orders/{orderId}/receipt";
    private static final LocalDateTime APPROVED_AT = LocalDateTime.of(2026, 1, 1, 3, 4, 5);
    private static final String PORTONE_STORE = "receipt-test-portone-store";
    private static final String PORTONE_CHANNEL = "receipt-test-portone-channel";
    private static final String PG_SECRET_REFERENCE = "receipt-test-merchant-reference";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private ObjectMapper json;

    private TestFixtures fixtures;
    private long schoolId;
    private long merchantId;
    private long merchantPgId;
    private long storeId;
    private long memberId;
    private String businessRegistrationNumber;
    private String customerAuth;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbc);
        var unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("영수증-" + unique);
        businessRegistrationNumber = String.format("%010d", unique.hashCode() & Integer.MAX_VALUE);
        merchantId = fixtures.createMerchant(businessRegistrationNumber, BigDecimal.ZERO);
        jdbc.update("""
                INSERT INTO merchant_pg (merchant_id, pg_provider, client_key, secret_ref, portone_store_id)
                VALUES (?, 'INICIS_V2', ?, ?, ?)
                """, merchantId, PORTONE_CHANNEL, PG_SECRET_REFERENCE, PORTONE_STORE);
        merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id = ?", Long.class, merchantId);
        storeId = fixtures.createStore(merchantId, schoolId, "영수증 매장", "OPEN");
        memberId = fixtures.createMember(schoolId, unique + "@test.ac.kr", "ACTIVE");
        customerAuth = customerToken(memberId);
    }

    @Test
    void openApiDocumentsTheReceiptWireShape() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        long menuId = fixtures.createMenuItem(storeId, "영수증 메뉴", 4000, false);
        fixtures.createOrderLine(orderId, menuId, "영수증 메뉴", 4000, 1);
        createPayment(orderId, 1, "APPROVED", 4000, null);
        var receiptBody = receipt(orderId, customerAuth).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var receipt = json.readTree(receiptBody).path("data");

        String body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var spec = json.readTree(body);
        var components = spec.path("components");
        var schemas = components.path("schemas");
        var paths = spec.path("paths");
        var operation = paths.path(RECEIPT_PATH).path("get");
        var parameters = operation.path("parameters");
        assertThat(parameters).hasSize(1);
        assertThat(parameters.get(0).path("name").asText()).isEqualTo("orderId");
        assertThat(parameters.get(0).path("in").asText()).isEqualTo("path");

        var security = components.path("securitySchemes").path("customerBearer");
        assertThat(security.path("type").asText()).isEqualTo("http");
        assertThat(security.path("scheme").asText()).isEqualTo("bearer");
        assertThat(security.path("bearerFormat").asText()).isEqualTo("JWT");
        assertThat(operation.path("security").get(0).path("customerBearer").isArray()).isTrue();

        var responses = operation.path("responses");
        assertThat(responses.properties()).extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("200", "400", "401", "403", "404", "409");
        var success = responses.path("200");
        var header = success.path("headers").path("Cache-Control");
        assertThat(header.path("required").asBoolean()).isTrue();
        assertThat(header.path("schema").path("type").asText()).isEqualTo("string");
        assertThat(header.path("schema").path("enum")).map(JsonNode::asText).containsExactly("no-store");
        assertThat(success.path("content").path("application/json").path("schema").path("$ref").asText())
                .isEqualTo("#/components/schemas/ApiResponseOrderReceiptResponse");
        for (var code : new String[]{"400", "401", "403", "404", "409"}) {
            var error = responses.path(code).path("content").path("application/json").path("schema");
            assertThat(error.path("$ref").asText()).isEqualTo("#/components/schemas/ApiResponse");
        }

        var receiptSchema = schemas.path("OrderReceiptResponse");
        assertSchemaMatchesRequiredKeys(receiptSchema, receipt);
        assertSchemaMatchesRequiredKeys(schemas.path("OrderReceiptPayment"), receipt.path("payment"));
        assertSchemaMatchesRequiredKeys(schemas.path("ReceiptSeller"), receipt.path("seller"));
        // 주문 상세와 같은 스키마라 재주문용 선택 필드(menuId · optionItemIds)가 속성에는 있지만, 영수증 응답은 담지 않으므로 필수가 아니다.
        assertSchemaMatchesRequiredKeys(schemas.path("CustomerOrderLine"), receipt.path("items").get(0), "menuId", "optionItemIds");
        assertThat(receiptSchema.path("properties").path("items").path("items").path("$ref").asText())
                .isEqualTo("#/components/schemas/CustomerOrderLine");
        assertThat(schemas.path("OrderDetailResponse").path("properties").path("items").path("items").path("$ref").asText())
                .isEqualTo("#/components/schemas/CustomerOrderLine");
        assertThat(schemas.path("OrderStaffDetailResponse").path("properties").path("items").path("items").path("$ref").asText())
                .isNotEqualTo("#/components/schemas/CustomerOrderLine");

        var seller = receiptSchema.path("properties").path("seller");
        assertThat(seller.has("$ref")).isFalse();
        assertThat(seller.has("type")).isFalse();
        assertThat(seller.has("allOf")).isFalse();
        assertThat(seller.path("anyOf")).satisfiesExactlyInAnyOrder(
                node -> assertThat(node.path("$ref").asText()).isEqualTo("#/components/schemas/ReceiptSeller"),
                node -> assertThat(node.path("type").asText()).isEqualTo("null"));

        var payment = schemas.path("OrderReceiptPayment").path("properties");
        for (var field : new String[]{"method", "methodCode", "easyPayProvider", "maskedCardNumber", "approvalNumber"}) {
            assertThat(payment.path(field).path("type")).map(JsonNode::asText).containsExactlyInAnyOrder("string", "null");
            assertThat(receipt.path("payment").path(field).isNull()).isTrue();
        }
        assertThat(payment.path("installmentMonths").path("type")).map(JsonNode::asText)
                .containsExactlyInAnyOrder("integer", "null");
        assertThat(receipt.path("payment").path("installmentMonths").isNull()).isTrue();
    }

    /** 스키마의 필수 키는 응답이 실제로 내는 키와 같고, 속성은 거기에 {@code optionalKeys}를 더한 것이다. 선택 키는 응답에 없어야 한다. */
    private static void assertSchemaMatchesRequiredKeys(JsonNode schema, JsonNode value, String... optionalKeys) {
        var keys = value.properties().stream().map(Map.Entry::getKey).toList();
        assertThat(keys).isNotEmpty();
        for (var optional : optionalKeys) {
            assertThat(keys).doesNotContain(optional);
        }
        var properties = new java.util.ArrayList<>(keys);
        properties.addAll(java.util.List.of(optionalKeys));
        assertThat(schema.path("properties").properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrderElementsOf(properties);
        assertThat(schema.path("required")).map(JsonNode::asText).containsExactlyInAnyOrderElementsOf(keys);
    }

    @Test
    void approvedReceiptShowsPurchasedItemsSellerAndMaskedPaymentDetails() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        long menuId = fixtures.createMenuItem(storeId, "이전 메뉴", 2000, false);
        long optionGroupId = fixtures.createOptionGroup(menuId, "온도", "TEMPERATURE", true, 1, 1);
        long optionId = fixtures.createOptionItem(optionGroupId, "ICE", 0, true);
        long lineId = fixtures.createOrderLine(orderId, menuId, "주문한 아메리카노", 2000, 2);
        fixtures.createOrderLineOption(lineId, optionId, "온도", "주문한 ICE");
        jdbc.update("UPDATE orders SET discount_amount = 500, total_amount = 3500 WHERE id = ?", orderId);

        long paymentId = createPayment(orderId, 1, "APPROVED", 3500, "PaymentMethodCard");
        jdbc.update("""
                UPDATE payment SET card_last_four = '1234', installment_months = 3, approval_number = '54321098'
                WHERE id = ?
                """, paymentId);
        var orderCode = jdbc.queryForObject("SELECT order_code FROM orders WHERE id = ?", String.class, orderId);

        String response = receipt(orderId, customerAuth)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.data.orderId").value(orderId))
                .andExpect(jsonPath("$.data.orderCode").value(orderCode))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.pickupNo").value(1))
                .andExpect(jsonPath("$.data.store.storeId").value(storeId))
                .andExpect(jsonPath("$.data.store.name").value("영수증 매장"))
                .andExpect(jsonPath("$.data.seller.businessName").value("테스트상호"))
                .andExpect(jsonPath("$.data.seller.representativeName").value("테스트대표"))
                .andExpect(jsonPath("$.data.seller.businessRegistrationNumber").value(businessRegistrationNumber))
                .andExpect(jsonPath("$.data.seller.phone").value("010-0000-0000"))
                .andExpect(jsonPath("$.data.seller.address").value("테스트주소"))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].menuName").value("주문한 아메리카노"))
                .andExpect(jsonPath("$.data.items[0].options[0]").value("주문한 ICE"))
                .andExpect(jsonPath("$.data.items[0].unitPrice").value(2000))
                .andExpect(jsonPath("$.data.items[0].quantity").value(2))
                .andExpect(jsonPath("$.data.items[0].lineAmount").value(4000))
                .andExpect(jsonPath("$.data.subtotalAmount").value(4000))
                .andExpect(jsonPath("$.data.discountAmount").value(500))
                .andExpect(jsonPath("$.data.paidAmount").value(3500))
                .andExpect(jsonPath("$.data.refundedAmount").value(0))
                .andExpect(jsonPath("$.data.refundStatus").value(nullValue()))
                .andExpect(jsonPath("$.data.payment.method").value("카드 결제"))
                .andExpect(jsonPath("$.data.payment.methodCode").value("PaymentMethodCard"))
                .andExpect(jsonPath("$.data.payment.easyPayProvider").value(nullValue()))
                .andExpect(jsonPath("$.data.payment.maskedCardNumber").value("**** **** **** 1234"))
                .andExpect(jsonPath("$.data.payment.installmentMonths").value(3))
                .andExpect(jsonPath("$.data.payment.approvalNumber").value("54321098"))
                .andExpect(jsonPath("$.data.payment.cardNumber").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.payment.cardLastFour").doesNotHaveJsonPath())
                .andExpect(content().string(not(containsString(paymentKey(orderId, 1)))))
                .andExpect(content().string(not(containsString(pgOrderId(orderId, 1)))))
                .andExpect(content().string(not(containsString(PORTONE_STORE))))
                .andExpect(content().string(not(containsString(PORTONE_CHANNEL))))
                .andExpect(content().string(not(containsString(PG_SECRET_REFERENCE))))
                .andReturn().getResponse().getContentAsString();
        var data = json.readTree(response).path("data");
        assertThat(OffsetDateTime.parse(data.path("payment").path("approvedAt").asText()).toInstant())
                .isEqualTo(APPROVED_AT.toInstant(ZoneOffset.UTC));

        String repeatedResponse = receipt(orderId, customerAuth).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(repeatedResponse).path("data")).isEqualTo(data);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NONE", value = {
            "532750, 4321, 5327 **** **** 4321",
            "53275012, 4321, 5327 **** **** 4321",
            "532750, NONE, 5327 50** **** ****",
            "NONE, 4321, **** **** **** 4321"})
    void maskedCardNumberShowsOnlyStoredBinAndTrailingDigits(String bin, String lastFour, String expected)
            throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        long paymentId = createPayment(orderId, 1, "APPROVED", 1500, "PaymentMethodCard");
        jdbc.update("UPDATE payment SET card_bin = ?, card_last_four = ?, card_issuer = 'CARD_COMPANY_HYUNDAI' "
                + "WHERE id = ?", bin, lastFour, paymentId);

        receipt(orderId, customerAuth).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payment.maskedCardNumber").value(expected))
                .andExpect(jsonPath("$.data.payment.cardBin").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.payment.cardIssuer").doesNotHaveJsonPath());
    }

    @Test
    void unrecordedPaymentFieldsAreExplicitNullsAndLaterFailureDoesNotHideApproval() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        createPayment(orderId, 1, "APPROVED", 4000, null);
        createPayment(orderId, 2, "FAILED", 4500, "PaymentMethodEasyPay");

        receipt(orderId, customerAuth).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paidAmount").value(4000))
                .andExpect(jsonPath("$.data.payment.approvedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.payment.method").hasJsonPath())
                .andExpect(jsonPath("$.data.payment.method", nullValue()))
                .andExpect(jsonPath("$.data.payment.methodCode").hasJsonPath())
                .andExpect(jsonPath("$.data.payment.methodCode", nullValue()))
                .andExpect(jsonPath("$.data.payment.easyPayProvider").hasJsonPath())
                .andExpect(jsonPath("$.data.payment.easyPayProvider", nullValue()))
                .andExpect(jsonPath("$.data.payment.maskedCardNumber").hasJsonPath())
                .andExpect(jsonPath("$.data.payment.maskedCardNumber", nullValue()))
                .andExpect(jsonPath("$.data.payment.installmentMonths").hasJsonPath())
                .andExpect(jsonPath("$.data.payment.installmentMonths", nullValue()))
                .andExpect(jsonPath("$.data.payment.approvalNumber").hasJsonPath())
                .andExpect(jsonPath("$.data.payment.approvalNumber", nullValue()));
    }

    @Test
    void partiallyRefundedReceiptCountsOnlySuccessfulRefundsAndIncludesEasyPayProvider() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        jdbc.update("UPDATE orders SET status = 'PARTIALLY_REFUNDED', partially_refunded_at = ? WHERE id = ?",
                APPROVED_AT.plusMinutes(3), orderId);
        long paymentId = createPayment(orderId, 1, "APPROVED", 4000, "PaymentMethodEasyPay");
        jdbc.update("UPDATE payment SET easy_pay_provider = 'KAKAOPAY' WHERE id = ?", paymentId);
        createStaffRefund(paymentId, 1200, "SUCCEEDED", 4000);
        createStaffRefund(paymentId, 300, "SUCCEEDED", 2800);
        createStaffRefund(paymentId, 500, "REQUESTED", 2500);

        receipt(orderId, customerAuth).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PARTIALLY_REFUNDED"))
                .andExpect(jsonPath("$.data.paidAmount").value(4000))
                .andExpect(jsonPath("$.data.refundedAmount").value(1500))
                .andExpect(jsonPath("$.data.refundStatus").value("REQUESTED"))
                .andExpect(jsonPath("$.data.payment.method").value("카카오페이"))
                .andExpect(jsonPath("$.data.payment.methodCode").value("PaymentMethodEasyPay"))
                .andExpect(jsonPath("$.data.payment.easyPayProvider").value("KAKAOPAY"))
                .andExpect(jsonPath("$.data.payment.maskedCardNumber", nullValue()));
    }

    @Test
    void legacyEasyPayUsesGenericLabelAndDoesNotGuessCardDetails() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        createPayment(orderId, 1, "APPROVED", 1500, "PaymentMethodEasyPay");

        receipt(orderId, customerAuth).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payment.method").value("간편결제"))
                .andExpect(jsonPath("$.data.payment.methodCode").value("PaymentMethodEasyPay"))
                .andExpect(jsonPath("$.data.payment.easyPayProvider", nullValue()))
                .andExpect(jsonPath("$.data.payment.installmentMonths", nullValue()))
                .andExpect(jsonPath("$.data.payment.maskedCardNumber", nullValue()))
                .andExpect(jsonPath("$.data.payment.approvalNumber", nullValue()));
    }

    @Test
    void canceledPaymentPreservesOriginalPaidAmountAndReportsFullRefund() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "CANCELED");
        long paymentId = createPayment(orderId, 1, "CANCELED", 4000, "PaymentMethodCard");
        jdbc.update("""
                INSERT INTO payment_cancel (payment_id, cancel_amount, cancel_reason, requested_by_type, status,
                    idempotency_key, succeeded_at)
                VALUES (?, 4000, '테스트 주문 취소', 'CUSTOMER', 'SUCCEEDED', ?, ?)
                """, paymentId, UUID.randomUUID().toString(), APPROVED_AT.plusMinutes(3));

        receipt(orderId, customerAuth).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paidAmount").value(4000))
                .andExpect(jsonPath("$.data.refundedAmount").value(4000))
                .andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"READY", "FAILED"})
    void receiptRequiresAnApprovedPayment(String paymentStatus) throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT");
        receipt(orderId, customerAuth).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PY009"));
        createPayment(orderId, 1, paymentStatus, 4000, null);
        receipt(orderId, customerAuth).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PY009"));
    }

    @Test
    void receiptRequiresAnActiveCustomerWhoOwnsTheOrder() throws Exception {
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        createPayment(orderId, 1, "APPROVED", 4000, "PaymentMethodCard");
        long otherId = fixtures.createMember(schoolId, UUID.randomUUID() + "@test.ac.kr", "ACTIVE");
        // 직원과 고객의 ID 숫자가 일치해도 주체 종류를 구분해야 한다.
        String staff = authHeader(new AuthUser(memberId, AuthUser.SubjectType.STAFF,
                AuthUser.Role.STAFF, null, merchantId));

        mvc.perform(get(RECEIPT_PATH, orderId)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("C002"));
        mvc.perform(get(RECEIPT_PATH, "not-an-order-id").header(HttpHeaders.AUTHORIZATION, customerAuth))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
        receipt(orderId, staff).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("C003"));
        receipt(orderId, customerToken(otherId)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OD005"));
        receipt(Long.MAX_VALUE, customerAuth).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OD005"));

        jdbc.update("UPDATE member SET status = 'SUSPENDED' WHERE id = ?", memberId);
        receipt(orderId, customerAuth).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_005"));
    }

    private ResultActions receipt(long orderId, String auth) throws Exception {
        return mvc.perform(get(RECEIPT_PATH, orderId).header(HttpHeaders.AUTHORIZATION, auth));
    }

    private long createPayment(long orderId, int attemptNo, String paymentStatus, int amount, String method) {
        boolean approved = "APPROVED".equals(paymentStatus) || "CANCELED".equals(paymentStatus);
        jdbc.update("""
                INSERT INTO payment (order_id, store_id, merchant_pg_id, pg_provider, attempt_no, pg_order_id,
                    payment_key, method, amount, status, approved_at, confirm_idempotency_key,
                    portone_store_id, portone_channel_key)
                VALUES (?, ?, ?, 'INICIS_V2', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, orderId, storeId, merchantPgId, attemptNo, pgOrderId(orderId, attemptNo),
                approved ? paymentKey(orderId, attemptNo) : null, method, amount, paymentStatus,
                approved ? APPROVED_AT : null, UUID.randomUUID().toString(), PORTONE_STORE, PORTONE_CHANNEL);
        return jdbc.queryForObject("SELECT id FROM payment WHERE order_id = ? AND attempt_no = ?",
                Long.class, orderId, attemptNo);
    }

    private void createStaffRefund(long paymentId, int amount, String refundStatus, int remainingAmount) {
        jdbc.update("""
                INSERT INTO payment_cancel (payment_id, cancel_amount, cancel_reason, requested_by_type, status,
                    idempotency_key, succeeded_at, request_type, client_idempotency_key, requested_by_id,
                    policy_hours_snapshot, pg_remaining_amount)
                VALUES (?, ?, '테스트 주문 환불', 'STAFF', ?, ?, ?, 'STAFF_REFUND', ?, 1, 72, ?)
                """, paymentId, amount, refundStatus, UUID.randomUUID().toString(),
                "SUCCEEDED".equals(refundStatus) ? APPROVED_AT.plusMinutes(3) : null,
                UUID.randomUUID().toString(), remainingAmount);
    }

    private String customerToken(long id) {
        return authHeader(new AuthUser(id, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null));
    }

    private String authHeader(AuthUser user) {
        return "Bearer " + tokens.encode(user, Instant.now());
    }

    private String paymentKey(long orderId, int attemptNo) {
        return "receipt-test-transaction-" + orderId + "-" + attemptNo;
    }

    private String pgOrderId(long orderId, int attemptNo) {
        return "receipt-test-payment-" + orderId + "-" + attemptNo;
    }
}
