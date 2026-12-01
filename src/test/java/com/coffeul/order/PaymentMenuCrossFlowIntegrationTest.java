package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.order.application.PaymentReconciliationJob;
import com.coffeul.payment.api.PaymentRecoveryApi;
import com.coffeul.payment.application.PaymentCancellationProcessor;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** #21·#23·#24가 함께 반영됐을 때의 실제 HTTP 경로 조합 검증. PG 응답만 모의한다. */
@ActiveProfiles("dev")
@TestPropertySource(properties = {"coffeul.payment.gateway=portone", "coffeul.payment.cancel.batch-size=100",
        "coffeul.payment.recovery.batch-size=100", "coffeul.payment.recovery.pending-grace-seconds=60",
        "coffeul.payment.portone.webhook-enabled=true",
        "coffeul.payment.portone.webhook-secret=whsec_" + PortOneOrderPaymentIntegrationTest.TEST_SIGNING_KEY})
class PaymentMenuCrossFlowIntegrationTest extends AbstractIntegrationTest {
    private static final String STORE = "store-cross-flow-test";
    private static final String CHANNEL = "channel-cross-flow-test";
    private static final int AMOUNT = 3000;
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private PaymentReconciliationJob reconciliation;
    @Autowired private PaymentRecoveryApi recovery;
    @Autowired private PaymentCancellationProcessor refunds;
    @Autowired private TransactionTemplate transaction;
    @MockitoBean private PortOnePaymentClient client;
    private long storeId;
    private long menuId;
    private long optionId;
    private String owner;
    private String customer;

    @BeforeEach
    void setUp() {
        Instant now = Instant.now();
        transaction.executeWithoutResult(status -> recovery.discover(now, now.plusSeconds(3600), 10000));
        jdbc.update("UPDATE payment_reconciliation SET next_retry_at=DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 1 DAY) WHERE status='WAITING'");
        jdbc.update("UPDATE payment_cancel SET next_retry_at=DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 1 DAY) WHERE status='REQUESTED'");
        var fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("품절·결제 조합-" + unique);
        long merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE), new BigDecimal("0.0300"));
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref,portone_store_id) "
                + "VALUES (?,'INICIS_V2',?,'synthetic-fixture',?)", merchantId, CHANNEL, STORE);
        storeId = fixtures.createStore(merchantId, schoolId, "조합 검증 매장", "OPEN");
        menuId = fixtures.createMenuItem(storeId, "카페라떼", AMOUNT, false);
        long groupId = fixtures.createOptionGroup(menuId, "사이즈", "SIZE", true, 1, 1);
        optionId = fixtures.createOptionItem(groupId, "기본", 0, true);
        long ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "cross-owner-" + unique,
                "test-password", "사장님", "ACTIVE");
        long memberId = fixtures.createMember(schoolId, unique + "@test.ac.kr", "ACTIVE");
        owner = bearer(new AuthUser(ownerId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId));
        customer = bearer(new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null));
    }

    @ParameterizedTest
    @CsvSource({"MENU,APP", "MENU,WEBHOOK", "MENU,RECOVERY", "OPTION,APP", "OPTION,WEBHOOK", "OPTION,RECOVERY"})
    void staffSoldOutChangeTriggersExactlyOneCompensationAndSurvivesReplay(String item, String trigger) throws Exception {
        Checkout order = createOrder();
        when(client.getPaidPayment(order.paymentId(), STORE)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new PortOnePaymentClient.PaidPayment(order.paymentId(), "transaction-" + order.id(), STORE,
                    CHANNEL, "INICIS_V2", "V2", "KRW", AMOUNT, "CARD", Instant.now());
        });
        changeSoldOut(item, true);
        if ("APP".equals(trigger)) {
            confirm(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY013"))
                    .andExpect(jsonPath("$.data.refundStatus").value("REQUESTED"));
        } else if ("WEBHOOK".equals(trigger)) {
            webhook(order).andExpect(status().isNoContent());
        } else {
            jdbc.update("UPDATE payment SET created_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 2 MINUTE) WHERE order_id=?", order.id());
            assertThat(reconciliation.processBatch()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT r.status FROM payment_reconciliation r JOIN payment p ON p.id=r.payment_id "
                    + "WHERE p.order_id=?", String.class, order.id())).isEqualTo("COMPLETE");
        }
        assertRejectedWithoutPickup(order);
        assertThat(jdbc.queryForObject("SELECT c.requested_by_type FROM payment_cancel c JOIN payment p ON p.id=c.payment_id "
                + "WHERE p.order_id=?", String.class, order.id())).isEqualTo("SYSTEM");
        when(client.cancelFullPayment(any(), anyString(), eq("ADMIN"), anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return true;
        });
        assertThat(refunds.processBatch()).isEqualTo(1);
        changeSoldOut(item, false);
        confirm(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY013"))
                .andExpect(jsonPath("$.data.refundStatus").value("SUCCEEDED"));
        webhook(order).andExpect(status().isNoContent());
        assertThat(reconciliation.processBatch()).isZero();
        assertThat(refunds.processBatch()).isZero();
        assertRejectedWithoutPickup(order);
        mvc.perform(get("/api/v1/orders/{id}/payment", order.id()).header("Authorization", customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.payment.status").value("CANCELED"))
                .andExpect(jsonPath("$.data.refund.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.refund.amount").value(AMOUNT));
        verify(client, times(1)).getPaidPayment(order.paymentId(), STORE);
        verify(client, times(1)).cancelFullPayment(any(), anyString(), eq("ADMIN"), anyString());
    }

    private void assertRejectedWithoutPickup(Checkout order) {
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, order.id())).isEqualTo("REJECTED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE id=? "
                + "AND (pickup_no IS NOT NULL OR placed_at IS NOT NULL OR business_date IS NOT NULL)", Integer.class, order.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='REQUESTED'",
                Integer.class, order.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id=? AND to_status='REJECTED'",
                Integer.class, order.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_cancel c JOIN payment p ON p.id=c.payment_id WHERE p.order_id=?",
                Integer.class, order.id())).isEqualTo(1);
    }

    private Checkout createOrder() throws Exception {
        String body = mvc.perform(post("/api/v1/orders").header("Authorization", customer)
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("storeId", storeId, "withdrawalLimitAgreed", true,
                        "items", List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of(optionId)))))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var data = mapper.readTree(body).path("data");
        return new Checkout(data.path("orderId").asLong(), data.at("/payment/portOne/paymentId").asText());
    }

    private void changeSoldOut(String item, boolean soldOut) throws Exception {
        String route = "MENU".equals(item) ? "/api/v1/staff/stores/{storeId}/menus/{id}/sold-out"
                : "/api/v1/staff/stores/{storeId}/option-items/{id}/sold-out";
        mvc.perform(patch(route, storeId, "MENU".equals(item) ? menuId : optionId).header("Authorization", owner)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("soldOut", soldOut))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.soldOut").value(soldOut));
    }

    private ResultActions confirm(Checkout order) throws Exception {
        return mvc.perform(post("/api/v1/payments/confirm").header("Authorization", customer).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("orderId", order.id(), "paymentId", order.paymentId()))));
    }

    private ResultActions webhook(Checkout order) throws Exception {
        String body = mapper.writeValueAsString(Map.of("type", "Transaction.Paid", "data", Map.of("paymentId", order.paymentId(), "storeId", STORE)));
        String id = "cross-flow-" + order.id();
        long timestamp = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Base64.getDecoder().decode(PortOneOrderPaymentIntegrationTest.TEST_SIGNING_KEY), "HmacSHA256"));
        String signature = "v1," + Base64.getEncoder().encodeToString(mac.doFinal((id + "." + timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        return mvc.perform(post("/api/v1/payments/webhooks/portone").contentType(MediaType.APPLICATION_JSON)
                .header("webhook-id", id).header("webhook-timestamp", timestamp).header("webhook-signature", signature).content(body));
    }

    private String bearer(AuthUser user) { return "Bearer " + tokens.encode(user, Instant.now()); }
    private record Checkout(long id, String paymentId) { }
}
