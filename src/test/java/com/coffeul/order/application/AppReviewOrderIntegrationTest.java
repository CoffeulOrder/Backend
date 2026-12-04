package com.coffeul.order.application;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.order.api.OrderReadyEvent;
import com.coffeul.payment.application.PaymentCancellationProcessor;
import com.coffeul.payment.application.PortOneReviewChannel;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RecordApplicationEvents
@TestPropertySource(properties = {"coffeul.payment.gateway=portone", "coffeul.app-review.enabled=true",
        "coffeul.app-review.interval-ms=3600000", "coffeul.app-review.portone-store-id=review-test-store",
        "coffeul.app-review.portone-channel-key=review-test-channel", "coffeul.app-review.portone-proof-payment-id=proof-test"})
class AppReviewOrderIntegrationTest extends AbstractIntegrationTest {
    private static final String TEST_STORE = "review-test-store";
    private static final String TEST_CHANNEL = "review-test-channel";
    private static final String PASSWORD = "review-fixture-1!";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private AppReviewOrderJob job;
    @Autowired private PortOneReviewChannel channel;
    @Autowired private PaymentCancellationProcessor refunds;
    @MockitoBean private PortOnePaymentClient portOne;

    private TestFixtures fixtures;
    private long school;
    private long merchant;
    private long store;
    private long menu;
    private long publicStore;
    private long publicMenu;
    private long publicMember;
    private long reviewer;
    private String reviewerEmail;
    private String reviewerBearer;
    private String publicBearer;

    @BeforeEach
    void prepare() {
        fixtures = new TestFixtures(jdbc);
        String suffix = UUID.randomUUID().toString();
        school = fixtures.createSchool("심사-" + suffix);
        merchant = fixtures.createMerchant(businessNo(), BigDecimal.ZERO);
        store = fixtures.createStore(merchant, school, "Test Cafe", "OPEN");
        jdbc.update("UPDATE store SET app_review = TRUE WHERE id = ?", store);
        configureMerchant(merchant, TEST_STORE, TEST_CHANNEL);
        menu = fixtures.createMenuItem(store, "라떼", 4500, false);
        fixtures.linkMenuItemToCategory(menu, fixtures.createCategory(store, "커피"));

        long publicMerchant = fixtures.createMerchant(businessNo(), new BigDecimal("0.0300"));
        publicStore = fixtures.createStore(publicMerchant, school, "실매장", "OPEN");
        configureMerchant(publicMerchant, "normal-store", "normal-channel");
        publicMenu = fixtures.createMenuItem(publicStore, "아메리카노", 4500, false);
        publicMember = fixtures.createMemberWithPassword(school, "normal-" + suffix + "@test.ac.kr", PASSWORD, "ACTIVE");
        reviewerEmail = "review-" + suffix + "@test.ac.kr";
        reviewer = createReviewer(reviewerEmail);
        reviewerBearer = bearer(reviewer, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, null);
        publicBearer = bearer(publicMember, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, null);
        proof("TEST");
    }

    @Test
    void provisioningIsRepeatableAndPreservesRegularStoreWithSameName() throws Exception {
        long backup = createReviewer("seed-backup-" + UUID.randomUUID() + "@test.ac.kr");
        jdbc.update("UPDATE store SET name = 'Test Cafe' WHERE id = ?", publicStore);
        String sql = Files.readString(Path.of("qa-data/app-review/provision.sql"));
        String createProcedure = sql.substring(sql.indexOf("CREATE PROCEDURE"), sql.indexOf("$$\nDELIMITER ;"));
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement();
                 var variables = connection.prepareStatement("SET @reviewSchoolId=?, @reviewMerchantId=?, "
                         + "@reviewMemberOneId=?, @reviewMemberTwoId=?")) {
                variables.setLong(1, school);
                variables.setLong(2, merchant);
                variables.setLong(3, reviewer);
                variables.setLong(4, backup);
                variables.execute();
                statement.execute(createProcedure);
                try {
                    statement.execute("CALL provision_app_review_catalog()");
                    statement.execute("CALL provision_app_review_catalog()");
                } finally {
                    statement.execute("DROP PROCEDURE provision_app_review_catalog");
                }
            }
            return null;
        });

        assertThat(jdbc.queryForList("SELECT name FROM store WHERE merchant_id = ? AND app_review", String.class, merchant))
                .containsExactlyInAnyOrder("Test Cafe", "범석관 커플", "뉴밀레니엄센터 커플");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM menu_item m JOIN store s ON s.id = m.store_id "
                        + "WHERE s.merchant_id = ? AND m.name = '아메리카노' AND m.status = 'ACTIVE' AND NOT m.is_sold_out",
                Integer.class, merchant)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT app_review FROM store WHERE id = ?", Boolean.class, publicStore)).isFalse();
    }

    @Test
    void separatesCustomerCatalogOrdersAndStaffDirectAccess() throws Exception {
        mvc.perform(get("/api/v1/stores").header("Authorization", publicBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].storeId").value(publicStore));
        mvc.perform(get("/api/v1/stores").header("Authorization", reviewerBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].storeId").value(store))
                .andExpect(jsonPath("$.data[0].status").value("OPEN"));
        for (String suffix : List.of("", "/categories", "/menus", "/menus/" + menu)) {
            String path = "/api/v1/stores/{id}" + suffix;
            mvc.perform(get(path, store).header("Authorization", reviewerBearer)).andExpect(status().isOk());
            mvc.perform(get(path, store).header("Authorization", publicBearer)).andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/v1/stores/{id}/menus", store)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/stores/{id}/menus", publicStore)).andExpect(status().isOk());
        create(store, menu, publicBearer).andExpect(status().isNotFound());
        create(publicStore, publicMenu, reviewerBearer).andExpect(status().isNotFound());

        long staff = fixtures.createStaffAccount(merchant, "OWNER", UUID.randomUUID().toString(), PASSWORD, "검증", "ACTIVE");
        String staffBearer = bearer(staff, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, merchant);
        mvc.perform(get("/api/v1/staff/stores").header("Authorization", staffBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/v1/staff/stores/{id}/orders/active", store).header("Authorization", staffBearer))
                .andExpect(status().isNotFound());
        var checkout = createReviewOrder();
        confirm(checkout, "TEST").andExpect(status().isOk());
        mvc.perform(post("/api/v1/staff/orders/{id}/accept", checkout.id()).header("Authorization", staffBearer))
                .andExpect(status().isNotFound());
    }

    @Test
    void verifiedAccountCanCrossTermsAndAnotherAccountSurvivesWithdrawal() throws Exception {
        String otherEmail = "backup-" + UUID.randomUUID() + "@test.ac.kr";
        long otherMember = createReviewer(otherEmail);
        var first = login(reviewerEmail).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var firstData = json.readTree(first).path("data");
        assertThat(tokens.decode(firstData.path("accessToken").asText()).appReview()).isTrue();
        String refresh = firstData.path("refreshToken").asText();
        jdbc.update("UPDATE refresh_token SET created_at = '2020-01-01 00:00:00' WHERE subject_type = 'MEMBER' AND subject_id = ?",
                reviewer);
        mvc.perform(post("/api/v1/auth/refresh").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("refreshToken", refresh))))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/v1/members/me").header("Authorization", reviewerBearer).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("password", PASSWORD))))
                .andExpect(status().isOk());
        login(reviewerEmail).andExpect(status().isUnauthorized());
        login(otherEmail).andExpect(status().isOk()).andExpect(jsonPath("$.data.member.memberId").value(otherMember));
    }

    @Test
    void checkoutStaysClosedUntilPortOneConfirmsTestModeAndLiveApprovalIsRejected() throws Exception {
        proof("LIVE");
        create(store, menu, reviewerBearer).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PY006"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE member_id = ?", Integer.class, reviewer)).isZero();
        create(publicStore, publicMenu, publicBearer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.payment.portOne.channelKey").value("normal-channel"));

        proof("TEST");
        var checkout = createReviewOrder();
        confirm(checkout, "LIVE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PY011"));
        assertThat(orderStatus(checkout)).isEqualTo("PENDING_PAYMENT");
        confirm(checkout, "TEST").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REQUESTED"));
        assertThat(jdbc.queryForObject("SELECT app_review FROM payment WHERE order_id = ?", Boolean.class, checkout.id())).isTrue();
    }

    @Test
    void eachPaidOrderAdvancesOnScheduleAndPublishesOneReadyEvent(ApplicationEvents events) throws Exception {
        var first = createReviewOrder();
        var second = createReviewOrder();
        long ordinary = fixtures.createOrder(publicMember, publicStore, school, "REQUESTED");
        confirm(first, "TEST").andExpect(status().isOk());
        confirm(second, "TEST").andExpect(status().isOk());
        Instant firstDue = stepDue(first);
        Instant bothDue = stepDue(second);
        assertThat(firstDue).isBeforeOrEqualTo(bothDue);
        assertThat(firstDue).isEqualTo(placedAt(first).plusSeconds(30));
        assertThat(jdbc.queryForObject("SELECT request_deadline_at FROM orders WHERE id = ?", LocalDateTime.class, first.id())
                .toInstant(ZoneOffset.UTC)).isEqualTo(placedAt(first).plusSeconds(180));
        job.advanceDueOrders(firstDue.minusNanos(1_000));
        assertThat(orderStatus(first)).isEqualTo("REQUESTED");

        try (var threads = Executors.newFixedThreadPool(2)) {
            var a = threads.submit(() -> job.advanceDueOrders(bothDue));
            var b = threads.submit(() -> job.advanceDueOrders(bothDue));
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
        }
        assertThat(orderStatus(first)).isEqualTo("ACCEPTED");
        assertThat(orderStatus(second)).isEqualTo("ACCEPTED");
        assertThat(stepDue(first)).isEqualTo(bothDue.plusSeconds(20));
        job.advanceDueOrders(bothDue.plusSeconds(20));
        assertThat(orderStatus(first)).isEqualTo("MAKING");
        assertThat(stepDue(first)).isEqualTo(bothDue.plusSeconds(50));
        job.advanceDueOrders(bothDue.plusSeconds(50));
        assertThat(orderStatus(first)).isEqualTo("READY");
        assertThat(stepDue(first)).isEqualTo(bothDue.plusSeconds(110));
        assertThat(events.stream(OrderReadyEvent.class).filter(e -> e.orderId().equals(first.id()))).hasSize(1);
        assertThat(events.stream(OrderReadyEvent.class).filter(e -> e.orderId().equals(second.id()))).hasSize(1);
        job.advanceDueOrders(bothDue.plusSeconds(110));
        job.advanceDueOrders(bothDue.plusSeconds(120));
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, ordinary)).isEqualTo("REQUESTED");
        for (var checkout : List.of(first, second)) {
            assertThat(orderStatus(checkout)).isEqualTo("COMPLETED");
            assertThat(jdbc.queryForList("SELECT to_status FROM order_status_history WHERE order_id = ? ORDER BY id",
                    String.class, checkout.id())).containsExactly("PENDING_PAYMENT", "REQUESTED", "ACCEPTED", "MAKING", "READY", "COMPLETED");
        }
    }

    @Test
    void canceledReviewOrderStopsAndRefundsThroughExistingWorker() throws Exception {
        var checkout = createReviewOrder();
        confirm(checkout, "TEST").andExpect(status().isOk());
        Instant due = stepDue(checkout);
        when(portOne.cancelFullPayment(any(), anyString(), anyString(), anyString())).thenReturn(true);
        mvc.perform(post("/api/v1/orders/{id}/cancel", checkout.id()).header("Authorization", reviewerBearer))
                .andExpect(status().isAccepted());
        refunds.processBatch();
        job.advanceDueOrders(due.plusSeconds(150));
        assertThat(orderStatus(checkout)).isEqualTo("CANCELED");
        assertThat(stepDue(checkout)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE order_id = ?", String.class, checkout.id()))
                .isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT status FROM payment_cancel WHERE payment_id = (SELECT id FROM payment WHERE order_id = ?)",
                String.class, checkout.id())).isEqualTo("SUCCEEDED");
    }

    private void configureMerchant(long merchantId, String storeId, String channelKey) {
        jdbc.update("""
                INSERT INTO merchant_pg (merchant_id, pg_provider, client_key, secret_ref, portone_store_id)
                VALUES (?, 'INICIS_V2', ?, 'test-fixture', ?)
                """, merchantId, channelKey, storeId);
    }

    private long createReviewer(String email) {
        long member = fixtures.createMemberWithPassword(school, email, PASSWORD, "ACTIVE");
        jdbc.update("UPDATE member SET app_review = TRUE, student_verified_at = '2020-02-28 00:00:00' WHERE id = ?", member);
        return member;
    }

    private String businessNo() {
        return String.format("%010d", UUID.randomUUID().hashCode() & 0x7fffffff);
    }

    private void proof(String type) {
        when(portOne.getCheckoutState("proof-test", TEST_STORE)).thenReturn(Optional.of(new PortOnePaymentClient.CheckoutState(
                "CANCELLED", "proof-test", TEST_STORE, TEST_CHANNEL, "INICIS_V2", "V2", "KRW", 4500, type)));
        channel.checkChannel();
    }

    private ResultActions create(long storeId, long menuId, String bearer) throws Exception {
        return mvc.perform(post("/api/v1/orders").header("Authorization", bearer)
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("storeId", storeId, "withdrawalLimitAgreed", true,
                        "items", List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of()))))));
    }

    private Checkout createReviewOrder() throws Exception {
        JsonNode data = json.readTree(create(store, menu, reviewerBearer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.payment.portOne.channelKey").value(TEST_CHANNEL))
                .andReturn().getResponse().getContentAsString()).path("data");
        return new Checkout(data.path("orderId").asLong(), data.path("payment").path("portOne").path("paymentId").asText());
    }

    private ResultActions confirm(Checkout checkout, String channelType) throws Exception {
        when(portOne.getPaidPayment(checkout.paymentId(), TEST_STORE)).thenReturn(new PortOnePaymentClient.PaidPayment(
                checkout.paymentId(), "review-test-" + checkout.id(), TEST_STORE, TEST_CHANNEL,
                "INICIS_V2", "V2", "KRW", 4500, "CARD", Instant.now(), channelType));
        return mvc.perform(post("/api/v1/payments/confirm").header("Authorization", reviewerBearer).contentType("application/json")
                .content(json.writeValueAsString(Map.of("orderId", checkout.id(), "paymentId", checkout.paymentId()))));
    }

    private ResultActions login(String email) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))));
    }

    private String bearer(long id, AuthUser.SubjectType type, AuthUser.Role role, Long merchantId) {
        return "Bearer " + tokens.encode(new AuthUser(id, type, role, school, merchantId), Instant.now());
    }

    private String orderStatus(Checkout order) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.id());
    }

    private Instant placedAt(Checkout order) {
        return jdbc.queryForObject("SELECT placed_at FROM orders WHERE id = ?", LocalDateTime.class, order.id())
                .toInstant(ZoneOffset.UTC);
    }

    private Instant stepDue(Checkout order) {
        var time = jdbc.queryForObject("SELECT app_review_next_at FROM orders WHERE id = ?", LocalDateTime.class, order.id());
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private record Checkout(long id, String paymentId) { }
}
