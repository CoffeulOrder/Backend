package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.order.application.OrderRequestTimeoutService;
import com.coffeul.order.application.OrderStaffActionService;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("dev")
@TestPropertySource(properties = {"coffeul.dev.payment-flow-enabled=true", "coffeul.payment.gateway=fake"})
class OrderAheadEventsIntegrationTest extends AbstractIntegrationTest {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);
    private static final long SILENCE_MILLIS = 250;
    private static final long EVENT_TIMEOUT_MILLIS = 5_000;

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private OrderStaffActionService staffActions;
    @Autowired private OrderRequestTimeoutService requestTimeout;
    @Autowired private TransactionTemplate transaction;
    @Autowired private ObjectMapper json;

    private TestFixtures fixtures;
    private HttpClient http;
    private long schoolId;
    private long storeId;
    private long otherStoreId;
    private long firstMember;
    private long secondMember;
    private AuthUser staff;
    private Instant placedAt;

    @BeforeEach
    void setUp() {
        http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(HTTP_TIMEOUT).build();
        fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString().substring(0, 8);
        schoolId = fixtures.createSchool("대기 알림 시험-" + unique);
        long merchant = fixtures.createMerchant(String.format("%010d", unique.hashCode() & 0x7fffffff),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchant, schoolId, "대기 알림 매장", "OPEN");
        otherStoreId = fixtures.createStore(merchant, schoolId, "다른 매장", "OPEN");
        firstMember = fixtures.createMember(schoolId, "ahead-a-" + unique + "@test.ac.kr", "ACTIVE");
        secondMember = fixtures.createMember(schoolId, "ahead-b-" + unique + "@test.ac.kr", "ACTIVE");
        long staffId = fixtures.createStaffAccount(merchant, "STAFF", "ahead-staff-" + unique,
                UUID.randomUUID().toString(), "대기 알림 시험 직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        staff = new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchant);
        placedAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
    }

    @AfterEach
    void closeHttpClient() {
        http.close();
    }

    @Test
    void onlyCustomerCanSubscribeToTheirOwnOrder() throws Exception {
        long orderId = createOrder(firstMember, storeId, "REQUESTED", 0);
        assertError(orderId, null, 401, "C002");
        assertError(orderId, staff, 403, "C003");
        assertError(orderId, customer(secondMember), 404, "OD005");
        assertError(Long.MAX_VALUE, customer(firstMember), 404, "OD005");

        try (var stream = connect(orderId, firstMember)) {
            assertNoFrame(stream);
        }
    }

    @Test
    void leavingTheQueueNotifiesOwnAndAllLaterWaitingSubscriptionsOnly() throws Exception {
        long changed = createOrder(firstMember, storeId, "MAKING", 0);
        long earlier = createOrder(secondMember, storeId, "REQUESTED", -10);
        long sameTime = createOrder(secondMember, storeId, "REQUESTED", 0);
        long laterFirst = createOrder(firstMember, storeId, "REQUESTED", 10);
        long laterSecond = createOrder(secondMember, storeId, "ACCEPTED", 20);
        long laterOtherStore = createOrder(secondMember, otherStoreId, "REQUESTED", 30);

        try (var ownStream = connect(changed, firstMember);
             var laterFirstStream = connect(laterFirst, firstMember);
             var secondDeviceStream = connect(laterFirst, firstMember);
             var laterSecondStream = connect(laterSecond, secondMember);
             var earlierStream = connect(earlier, secondMember);
             var sameTimeStream = connect(sameTime, secondMember);
             var otherStoreStream = connect(laterOtherStore, secondMember)) {
            assertAheadCount(laterFirst, firstMember, 3);
            assertAheadCount(laterSecond, secondMember, 4);

            staffActions.ready(staff, changed);

            assertEvent(ownStream, "ahead-count-changed");
            assertThat(ownStream.poll(EVENT_TIMEOUT_MILLIS)).isEqualTo(SseStream.END);
            assertEvent(laterFirstStream, "ahead-count-changed");
            assertEvent(secondDeviceStream, "ahead-count-changed");
            assertEvent(laterSecondStream, "ahead-count-changed");
            assertNoFrame(earlierStream);
            assertNoFrame(sameTimeStream);
            assertNoFrame(otherStoreStream);
            assertAheadCount(laterFirst, firstMember, 2);
            assertAheadCount(laterSecond, secondMember, 3);

            staffActions.ready(staff, changed);
            assertNoFrame(laterFirstStream);
            assertNoFrame(secondDeviceStream);
            assertNoFrame(laterSecondStream);
        }
    }

    @Test
    void onlyCommittedChangesInvalidateSubscribedAheadCount() throws Exception {
        long changed = createOrder(firstMember, storeId, "MAKING", 0);
        long waiting = createOrder(secondMember, storeId, "REQUESTED", 10);

        try (var stream = connect(waiting, secondMember)) {
            transaction.executeWithoutResult(status -> {
                staffActions.ready(staff, changed);
                assertNoFrame(stream);
                status.setRollbackOnly();
            });
            assertNoFrame(stream);
            assertAheadCount(waiting, secondMember, 1);

            transaction.executeWithoutResult(status -> {
                staffActions.ready(staff, changed);
                assertNoFrame(stream);
            });
            assertEvent(stream, "ahead-count-changed");
            assertAheadCount(waiting, secondMember, 0);
        }
    }

    @Test
    void customerCancellationStaffRejectionAndTimeoutEachInvalidateAheadCount() throws Exception {
        long waiting = createOrder(secondMember, storeId, "REQUESTED", 0);
        long canceled = createOrder(firstMember, storeId, "REQUESTED", -10);
        long rejected = createOrder(firstMember, storeId, "REQUESTED", -20);
        long expired = createOrder(firstMember, storeId, "REQUESTED", -180);
        jdbc.update("INSERT INTO merchant_pg (merchant_id, pg_provider, client_key, secret_ref) "
                + "VALUES (?, 'FAKE', 'fake_client_key_local_only', 'fake://local-only')", staff.merchantId());
        Long merchantPgId = jdbc.queryForObject("SELECT id FROM merchant_pg WHERE merchant_id = ?", Long.class,
                staff.merchantId());
        addApprovedPayment(canceled, merchantPgId, placedAt.minusSeconds(10));
        addApprovedPayment(rejected, merchantPgId, placedAt.minusSeconds(20));
        addApprovedPayment(expired, merchantPgId, placedAt.minusSeconds(180));

        try (var stream = connect(waiting, secondMember)) {
            assertAheadCount(waiting, secondMember, 3);

            assertRefundRequested(orderPath(canceled) + "/cancel", customer(firstMember), "{}", "CANCELED");
            assertEvent(stream, "ahead-count-changed");
            assertAheadCount(waiting, secondMember, 2);

            assertRefundRequested("/api/v1/staff/orders/" + rejected + "/reject", staff,
                    "{\"reasonCode\":\"STORE_BUSY\"}", "REJECTED");
            assertEvent(stream, "ahead-count-changed");
            assertAheadCount(waiting, secondMember, 1);

            assertThat(requestTimeout.cancelIfOverdue(expired, Instant.now())).isTrue();
            assertEvent(stream, "ahead-count-changed");
            assertAheadCount(waiting, secondMember, 0);
        }
    }

    @Test
    void reconnectCanRecoverMissedCountWithGetAndReceiveNewInvalidation() throws Exception {
        long first = createOrder(firstMember, storeId, "MAKING", 0);
        long second = createOrder(firstMember, storeId, "MAKING", 5);
        long waiting = createOrder(secondMember, storeId, "REQUESTED", 10);

        try (var stream = connect(waiting, secondMember)) {
            assertAheadCount(waiting, secondMember, 2);
        }
        staffActions.ready(staff, first);

        try (var stream = connect(waiting, secondMember)) {
            assertAheadCount(waiting, secondMember, 1);
            assertNoFrame(stream);

            staffActions.ready(staff, second);
            assertEvent(stream, "ahead-count-changed");
            assertAheadCount(waiting, secondMember, 0);
        }
    }

    @Test
    void ownOrderOutsideTheWaitingQueueGetsConnectedThenCompletes() throws Exception {
        long ready = createOrder(firstMember, storeId, "READY", 0);

        try (var stream = connect(ready, firstMember)) {
            assertThat(stream.poll(EVENT_TIMEOUT_MILLIS)).isEqualTo(SseStream.END);
        }
    }

    private long createOrder(long memberId, long atStore, String status, long delaySeconds) {
        long id = fixtures.createOrder(memberId, atStore, schoolId, status);
        Instant timestamp = placedAt.plusSeconds(delaySeconds);
        fixtures.setOrderTimes(id, timestamp, timestamp);
        return id;
    }

    private void addApprovedPayment(long orderId, Long merchantPgId, Instant approvedAt) {
        String reference = "ahead-test-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO payment (order_id, store_id, merchant_pg_id, pg_provider, attempt_no, pg_order_id,
                                     payment_key, amount, status, approved_at, confirm_idempotency_key)
                VALUES (?, ?, ?, 'FAKE', 1, ?, ?, 4000, 'APPROVED', ?, ?)
                """, orderId, storeId, merchantPgId, reference, "FAKE-" + reference, approvedAt,
                UUID.randomUUID().toString());
    }

    private AuthUser customer(long id) {
        return new AuthUser(id, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null);
    }

    private HttpRequest request(String path, String accept, AuthUser user) {
        return requestBuilder(path, accept, user).GET().build();
    }

    private HttpRequest.Builder requestBuilder(String path, String accept, AuthUser user) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept", accept)
                .timeout(HTTP_TIMEOUT);
        if (user != null) {
            builder.header("Authorization", "Bearer " + tokens.encode(user, Instant.now()));
        }
        return builder;
    }

    private static String orderPath(long orderId) {
        return "/api/v1/orders/" + orderId;
    }

    private void assertError(long orderId, AuthUser user, int status, String code) throws Exception {
        var response = http.send(request(orderPath(orderId) + "/events", "text/event-stream", user),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(json.readTree(response.body()).path("code").asText()).isEqualTo(code);
    }

    private void assertAheadCount(long orderId, long memberId, long count) throws Exception {
        var response = http.send(request(orderPath(orderId), "application/json", customer(memberId)),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var ahead = json.readTree(response.body()).at("/data/aheadCount");
        assertThat(ahead.isIntegralNumber()).isTrue();
        assertThat(ahead.asLong()).isEqualTo(count);
    }

    private void assertRefundRequested(String path, AuthUser user, String body, String expectedStatus) throws Exception {
        var request = requestBuilder(path, "application/json", user)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(202);
        var data = json.readTree(response.body()).path("data");
        assertThat(data.path("status").asText()).isEqualTo(expectedStatus);
        assertThat(data.path("refundStatus").asText()).isEqualTo("REQUESTED");
    }

    private SseStream connect(long orderId, long memberId) throws Exception {
        var response = http.send(request(orderPath(orderId) + "/events", "text/event-stream", customer(memberId)),
                HttpResponse.BodyHandlers.ofInputStream());
        var stream = new SseStream(response.body());
        try {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                    type -> assertThat(type).startsWith("text/event-stream"));
            assertEvent(stream, "connected");
            return stream;
        } catch (Exception | AssertionError error) {
            stream.close();
            throw error;
        }
    }

    private void assertEvent(SseStream stream, String event) throws Exception {
        var frame = stream.poll(EVENT_TIMEOUT_MILLIS);
        assertThat(frame).as("SSE event %s", event).isNotNull();
        assertThat(frame.event()).isEqualTo(event);
        var data = json.readTree(frame.data());
        assertThat(data.isObject()).isTrue();
        assertThat(data.isEmpty()).isTrue();
    }

    private static void assertNoFrame(SseStream stream) {
        assertThat(stream.poll(SILENCE_MILLIS)).isNull();
    }

    private record Frame(String event, String data) {
    }

    private static final class SseStream implements AutoCloseable {
        private static final Frame END = new Frame(null, null);

        private final InputStream body;
        private final BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
        private volatile IOException readFailure;

        private SseStream(InputStream body) {
            this.body = body;
            Thread.startVirtualThread(this::readFrames);
        }

        private void readFrames() {
            try (var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                String event = null;
                var data = new StringBuilder();
                for (String line; (line = reader.readLine()) != null; ) {
                    if (line.isEmpty()) {
                        if (event != null) {
                            frames.add(new Frame(event, data.toString()));
                        }
                        event = null;
                        data.setLength(0);
                    } else if (line.startsWith("event:")) {
                        event = line.substring("event:".length()).stripLeading();
                    } else if (line.startsWith("data:")) {
                        if (!data.isEmpty()) {
                            data.append('\n');
                        }
                        data.append(line.substring("data:".length()).stripLeading());
                    }
                }
            } catch (IOException error) {
                readFailure = error;
            } finally {
                frames.add(END);
            }
        }

        private Frame poll(long millis) {
            try {
                Frame frame = frames.poll(millis, TimeUnit.MILLISECONDS);
                if (frame == END && readFailure != null) {
                    throw new AssertionError("SSE stream ended with an I/O error", readFailure);
                }
                return frame;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for an SSE frame", error);
            }
        }

        @Override
        public void close() throws IOException {
            body.close();
        }
    }
}
