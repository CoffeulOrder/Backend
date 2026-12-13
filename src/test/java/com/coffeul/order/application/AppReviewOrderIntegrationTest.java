package com.coffeul.order.application;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.order.api.OrderReadyEvent;
import com.coffeul.payment.application.PaymentCancellationProcessor;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RecordApplicationEvents
@TestPropertySource(properties = {"coffeul.payment.gateway=portone", "coffeul.app-review.enabled=true",
        "coffeul.app-review.interval-ms=3600000"})
class AppReviewOrderIntegrationTest extends AbstractIntegrationTest {
    private static final String PASSWORD = "review-fixture-1!";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private AppReviewOrderJob job;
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
        configureReviewMerchant(merchant);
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
    }

    @Test
    void provisioningIsRepeatableAndPreservesRegularStoreWithSameName() throws Exception {
        long backup = createReviewer("seed-backup-" + UUID.randomUUID() + "@test.ac.kr");
        jdbc.update("DELETE FROM merchant_pg WHERE merchant_id = ?", merchant);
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
        assertThat(jdbc.queryForList("SELECT pg_provider FROM merchant_pg WHERE merchant_id = ?", String.class, merchant))
                .containsExactly("APP_REVIEW");
        createReviewOrder();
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
    void reviewOrderIsAutoApprovedLocallyWithoutCallingRealPortOne() throws Exception {
        var checkout = createReviewOrder();
        assertThat(orderStatus(checkout)).isEqualTo("REQUESTED");
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE order_id = ?", String.class, checkout.id()))
                .isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT app_review FROM payment WHERE order_id = ?", Boolean.class, checkout.id()))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT pg_provider FROM payment WHERE order_id = ?", String.class, checkout.id()))
                .isEqualTo("INICIS_V2");
        verifyNoInteractions(portOne);

        create(publicStore, publicMenu, publicBearer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.data.payment.pgProvider").value("INICIS_V2"))
                .andExpect(jsonPath("$.data.payment.portOne.channelKey").value("normal-channel"));
        verifyNoInteractions(portOne);
    }

    @Test
    void confirmCallOnAlreadyPlacedReviewOrderIsSafeAndStillCallsNoRealPg() throws Exception {
        var checkout = createReviewOrder();
        mvc.perform(post("/api/v1/payments/confirm").header("Authorization", reviewerBearer).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("orderId", checkout.id(), "paymentId", checkout.paymentId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REQUESTED"));
        verifyNoInteractions(portOne);
    }

    @Test
    void eachPaidOrderAdvancesOnScheduleAndPublishesOneReadyEvent(ApplicationEvents events) throws Exception {
        var first = createReviewOrder();
        var second = createReviewOrder();
        long ordinary = fixtures.createOrder(publicMember, publicStore, school, "REQUESTED");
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
        Instant due = stepDue(checkout);
        verifyNoInteractions(portOne);
        mvc.perform(post("/api/v1/orders/{id}/cancel", checkout.id()).header("Authorization", reviewerBearer))
                .andExpect(status().isAccepted());
        // processBatch()는 테스트 DB 전체의 due 건을 훑는 전역 배치라, 다른 테스트가 남긴 일반
        // 결제 취소 건도 같이 처리될 수 있다. 그래서 여기서는 모든 상호작용이 아니라 "이 심사용
        // 결제 건은 실제 PG를 거치지 않고도 CANCELED/SUCCEEDED로 끝난다"만 검증한다.
        refunds.processBatch();
        job.advanceDueOrders(due.plusSeconds(150));
        assertThat(orderStatus(checkout)).isEqualTo("CANCELED");
        assertThat(stepDue(checkout)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM payment WHERE order_id = ?", String.class, checkout.id()))
                .isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("SELECT status FROM payment_cancel WHERE payment_id = (SELECT id FROM payment WHERE order_id = ?)",
                String.class, checkout.id())).isEqualTo("SUCCEEDED");
    }

    @Test
    void reviewPaymentStoresNoPortOneValuesAndReceiptSaysItIsATestPayment() throws Exception {
        var checkout = createReviewOrder();
        assertThat(jdbc.queryForMap("SELECT portone_store_id, portone_channel_key, method FROM payment WHERE order_id = ?",
                checkout.id())).containsEntry("portone_store_id", null).containsEntry("portone_channel_key", null)
                .containsEntry("method", "APP_REVIEW");
        mvc.perform(get("/api/v1/orders/{id}/receipt", checkout.id()).header("Authorization", reviewerBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payment.method").value("테스트 결제(청구 없음)"))
                .andExpect(jsonPath("$.data.payment.methodCode").value("APP_REVIEW"));
        verifyNoInteractions(portOne);
    }

    @Test
    void reviewStoreWithoutTheInternalPaymentRowIsBlockedAndSavesNothing() throws Exception {
        jdbc.update("DELETE FROM merchant_pg WHERE merchant_id = ?", merchant);
        configureMerchant(merchant, "some-store", "some-channel");

        create(store, menu, reviewerBearer).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PY006"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE store_id = ?", Integer.class, store)).isZero();
        verifyNoInteractions(portOne);
    }

    @Test
    void regularStoreNeverUsesTheInternalReviewPaymentRow() throws Exception {
        long onlyReviewRow = fixtures.createMerchant(businessNo(), BigDecimal.ZERO);
        long regular = fixtures.createStore(onlyReviewRow, school, "오설정 매장", "OPEN");
        configureReviewMerchant(onlyReviewRow);
        long regularMenu = fixtures.createMenuItem(regular, "라떼", 4500, false);
        fixtures.linkMenuItemToCategory(regularMenu, fixtures.createCategory(regular, "커피"));

        create(regular, regularMenu, publicBearer).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PY006"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE store_id = ?", Integer.class, regular)).isZero();
    }

    @Test
    void replayingAnUnapprovedLegacyReviewOrderNeverReturnsAPgCheckout() throws Exception {
        String key = UUID.randomUUID().toString();
        create(store, menu, reviewerBearer, key).andExpect(status().isCreated());
        long orderId = jdbc.queryForObject("SELECT id FROM orders WHERE member_id = ? AND idempotency_key = ?",
                Long.class, reviewer, key);
        jdbc.update("UPDATE payment SET status = 'READY', method = NULL, payment_key = NULL, approved_at = NULL, "
                + "portone_store_id = 'legacy-store', portone_channel_key = 'legacy-channel' WHERE order_id = ?", orderId);

        create(store, menu, reviewerBearer, key).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PY006"))
                .andExpect(jsonPath("$.data.payment").doesNotExist());
        verifyNoInteractions(portOne);
    }

    @Test
    void replayingALegacyRealChargedReviewOrderNeverReturnsAPgCheckout() throws Exception {
        String key = UUID.randomUUID().toString();
        create(store, menu, reviewerBearer, key).andExpect(status().isCreated());
        jdbc.update("UPDATE payment SET method = 'PaymentMethodCard', portone_store_id = 'legacy-store', "
                + "portone_channel_key = 'legacy-channel' WHERE order_id = "
                + "(SELECT id FROM orders WHERE member_id = ? AND idempotency_key = ?)", reviewer, key);

        create(store, menu, reviewerBearer, key).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PY006"));
        verifyNoInteractions(portOne);
    }

    @Test
    void concurrentSameRequestKeepsOneOrderAndOneApproval() throws Exception {
        String key = UUID.randomUUID().toString();
        List<Integer> statuses = inParallel(() -> create(store, menu, reviewerBearer, key)
                .andReturn().getResponse().getStatus());

        assertThat(statuses).contains(201);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE member_id = ? AND idempotency_key = ?",
                Integer.class, reviewer, key)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment p JOIN orders o ON o.id = p.order_id "
                + "WHERE o.member_id = ? AND o.idempotency_key = ?", Integer.class, reviewer, key)).isEqualTo(1);
        verifyNoInteractions(portOne);
    }

    @Test
    void concurrentAndRepeatedCancelCreatesOnlyOneLocalCancellation() throws Exception {
        var checkout = createReviewOrder();
        List<Integer> statuses = inParallel(() -> mvc.perform(post("/api/v1/orders/{id}/cancel", checkout.id())
                .header("Authorization", reviewerBearer)).andReturn().getResponse().getStatus());
        refunds.processBatch();
        mvc.perform(post("/api/v1/orders/{id}/cancel", checkout.id()).header("Authorization", reviewerBearer));
        refunds.processBatch();

        assertThat(statuses).contains(202);
        assertThat(jdbc.queryForList("SELECT status FROM payment_cancel WHERE payment_id = "
                + "(SELECT id FROM payment WHERE order_id = ?)", String.class, checkout.id())).containsExactly("SUCCEEDED");
        org.mockito.Mockito.verify(portOne, org.mockito.Mockito.never()).cancelFullPayment(
                org.mockito.ArgumentMatchers.argThat(payment -> payment != null
                        && checkout.paymentId().equals(payment.paymentId())),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    private List<Integer> inParallel(Callable<Integer> request) throws Exception {
        try (var threads = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            Callable<Integer> gated = () -> {
                start.await();
                return request.call();
            };
            var first = threads.submit(gated);
            var second = threads.submit(gated);
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (var future : List.of(first, second)) {
                try {
                    statuses.add(future.get(20, TimeUnit.SECONDS));
                } catch (ExecutionException error) {
                    statuses.add(500);
                }
            }
            return statuses;
        }
    }

    private void configureReviewMerchant(long merchantId) {
        jdbc.update("INSERT INTO merchant_pg (merchant_id, pg_provider, secret_ref) VALUES (?, 'APP_REVIEW', 'none')",
                merchantId);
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

    private ResultActions create(long storeId, long menuId, String bearer) throws Exception {
        return create(storeId, menuId, bearer, UUID.randomUUID().toString());
    }

    private ResultActions create(long storeId, long menuId, String bearer, String idempotencyKey) throws Exception {
        return mvc.perform(post("/api/v1/orders").header("Authorization", bearer)
                .header("Idempotency-Key", idempotencyKey).contentType("application/json")
                .content(json.writeValueAsString(Map.of("storeId", storeId, "withdrawalLimitAgreed", true,
                        "items", List.of(Map.of("menuId", menuId, "quantity", 1, "optionItemIds", List.of()))))));
    }

    /** 심사용 주문은 생성 응답에서 바로 REQUESTED로 접수되고, 체크아웃을 열 portOne 정보는 전혀 내려오지 않는다. */
    private Checkout createReviewOrder() throws Exception {
        JsonNode data = json.readTree(create(store, menu, reviewerBearer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("REQUESTED"))
                .andExpect(jsonPath("$.data.appReview").value(true))
                .andExpect(jsonPath("$.data.payment.pgProvider").value("APP_REVIEW"))
                .andExpect(jsonPath("$.data.payment.portOne").doesNotExist())
                .andReturn().getResponse().getContentAsString()).path("data");
        return new Checkout(data.path("orderId").asLong(), data.path("payment").path("pgOrderId").asText());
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
