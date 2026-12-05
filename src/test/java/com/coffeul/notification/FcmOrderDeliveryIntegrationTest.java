package com.coffeul.notification;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.RefreshTokenRevoker;
import com.coffeul.auth.api.TokenIssuer;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.notification.application.FcmOrderDelivery;
import com.coffeul.notification.infrastructure.FcmClient;
import com.coffeul.order.api.OrderReadyEvent;
import com.coffeul.order.api.OrderRefundedEvent;
import com.coffeul.order.api.OrderRejectedEvent;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@TestPropertySource(properties = "coffeul.notification.fcm.interval-ms=3600000")
class FcmOrderDeliveryIntegrationTest extends AbstractIntegrationTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ApplicationEventPublisher events;
    @Autowired private TransactionTemplate transactions;
    @Autowired private FcmOrderDelivery delivery;
    @Autowired private TokenIssuer tokens;
    @Autowired private JwtAccessTokenService jwt;
    @Autowired private RefreshTokenRevoker refreshTokens;
    @MockitoBean private FcmClient client;
    private final FcmClient.Sender sender = mock(FcmClient.Sender.class);

    private TestFixtures fixtures;
    private long school;
    private long store;
    private long member;
    private long other;
    private long device;
    private String token;

    @BeforeEach
    void setup() {
        fixtures = new TestFixtures(jdbc);
        String suffix = UUID.randomUUID().toString();
        school = fixtures.createSchool("fcm-" + suffix);
        member = fixtures.createMember(school, "fcm-" + suffix + "@test.ac.kr", "ACTIVE");
        other = fixtures.createMember(school, "other-fcm-" + suffix + "@test.ac.kr", "ACTIVE");
        long merchant = fixtures.createMerchant(String.format("%010d", suffix.hashCode() & 0x7fffffff), BigDecimal.ZERO);
        store = fixtures.createStore(merchant, school, "FCM 테스트 매장", "OPEN");
        token = "fcm:" + suffix;
        var user = new AuthUser(member, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, school, null);
        String familyId = jwt.decodeAuthenticatedAccess(tokens.issue(user).accessToken()).sessionFamilyId();
        jdbc.update("""
                INSERT INTO fcm_device (member_id, token, session_family_id, active, registered_at)
                VALUES (?, ?, ?, TRUE, UTC_TIMESTAMP(6))
                """, member, token, familyId);
        device = jdbc.queryForObject("SELECT id FROM fcm_device WHERE token = ?", Long.class, token);
        when(client.enabled()).thenReturn(true);
        when(client.prepare()).thenReturn(sender);
        when(sender.send(anyString(), anyMap(), anyLong())).thenReturn(FcmClient.Result.SENT);
    }

    @Test
    void sendsOnlyCommittedEventsWithTheAndroidPayloadContract() {
        long ready = order("READY");
        LocalDateTime pickupDeadline = LocalDateTime.now(ZoneOffset.UTC).plusHours(1);
        jdbc.update("UPDATE orders SET pickup_no = 7, cleanup_available_at = ? WHERE id = ?",
                pickupDeadline, ready);
        long rejected = order("REJECTED");
        long refunded = order("COMPLETED");
        jdbc.update("UPDATE orders SET status = 'REFUNDED', refunded_at = UTC_TIMESTAMP(6) WHERE id = ?", refunded);

        publish(new OrderReadyEvent(ready, store, member, (short) 7));
        publish(new OrderReadyEvent(ready, store, member, (short) 7));
        publish(new OrderRejectedEvent(rejected, member, "SOLD_OUT"));
        publish(new OrderRefundedEvent(refunded, member, 4900));
        verify(sender, never()).send(anyString(), anyMap(), anyLong());

        delivery.deliver();
        delivery.deliver();

        String localTime = pickupDeadline.plusHours(9).format(DateTimeFormatter.ofPattern("HH:mm"));
        verify(sender).send(token, Map.of("type", "READY", "orderId", String.valueOf(ready),
                "storeName", "FCM 테스트 매장", "pickupNumber", "7", "deadline", localTime), 60);
        verify(sender).send(token, Map.of("type", "REJECTED", "orderId", String.valueOf(rejected), "reason", "메뉴가 품절됐어요"), 3600);
        verify(sender).send(token, Map.of("type", "REFUNDED", "orderId", String.valueOf(refunded), "amount", "4900"), 3600);
        assertThat(jdbc.queryForList("SELECT state FROM fcm_order_notification WHERE device_id = ?", String.class, device))
                .containsExactly("SENT", "SENT", "SENT");
    }

    @Test
    void rollingBackOrReassigningTheTokenCannotSendTheOldCustomersOrder() {
        long rejected = order("REJECTED");
        transactions.executeWithoutResult(transaction -> {
            events.publishEvent(new OrderRejectedEvent(rejected, member, null));
            transaction.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fcm_order_notification WHERE order_id = ?",
                Integer.class, rejected)).isZero();

        publish(new OrderRejectedEvent(rejected, member, null));
        jdbc.update("UPDATE fcm_device SET member_id = ?, registered_at = UTC_TIMESTAMP(6) WHERE id = ?", other, device);
        delivery.deliver();
        verify(sender, never()).send(anyString(), anyMap(), anyLong());
        assertThat(state(rejected)).isEqualTo("DROPPED");
    }

    @Test
    void doesNotSendAStalePickupAlert() {
        long order = order("READY");
        publish(new OrderReadyEvent(order, store, member, (short) 1));
        jdbc.update("UPDATE orders SET status = 'COMPLETED' WHERE id = ?", order);

        delivery.deliver();

        verify(sender, never()).send(anyString(), anyMap(), anyLong());
        assertThat(state(order)).isEqualTo("DROPPED");
    }

    @Test
    void doesNotSendReadyAfterThePickupDeadline() {
        long order = order("READY");
        jdbc.update("UPDATE orders SET cleanup_available_at = TIMESTAMPADD(MINUTE, -1, UTC_TIMESTAMP(6)) WHERE id = ?", order);
        publish(new OrderReadyEvent(order, store, member, (short) 1));

        delivery.deliver();

        verify(sender, never()).send(anyString(), anyMap(), anyLong());
        assertThat(state(order)).isEqualTo("DROPPED");
    }

    @Test
    void doesNotSendToARevokedSessionEvenIfTheDeviceRowIsStillActive() {
        long order = order("REJECTED");
        publish(new OrderRejectedEvent(order, member, null));
        transactions.executeWithoutResult(status -> refreshTokens.revokeAllForMember(member));

        delivery.deliver();

        verify(sender, never()).send(anyString(), anyMap(), anyLong());
        assertThat(state(order)).isEqualTo("DROPPED");
    }

    @Test
    void retriesTransientFailuresAndDeactivatesAnUnregisteredToken() {
        long order = order("REJECTED");
        publish(new OrderRejectedEvent(order, member, null));
        when(sender.send(anyString(), anyMap(), anyLong())).thenReturn(FcmClient.Result.RETRY, FcmClient.Result.UNREGISTERED);
        delivery.deliver();
        assertThat(state(order)).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("SELECT active FROM fcm_device WHERE id = ?", Boolean.class, device)).isTrue();

        jdbc.update("UPDATE fcm_order_notification SET available_at = UTC_TIMESTAMP(6) WHERE order_id = ?", order);
        delivery.deliver();
        assertThat(state(order)).isEqualTo("DROPPED");
        assertThat(jdbc.queryForObject("SELECT active FROM fcm_device WHERE id = ?", Boolean.class, device)).isFalse();
    }

    @Test
    void concurrentWorkersSendTheSameQueuedMessageOnce() throws Exception {
        long order = order("REJECTED");
        publish(new OrderRejectedEvent(order, member, null));
        var sendStarted = new CountDownLatch(1);
        var releaseSend = new CountDownLatch(1);
        when(sender.send(anyString(), anyMap(), anyLong())).thenAnswer(invocation -> {
            sendStarted.countDown();
            assertThat(releaseSend.await(10, TimeUnit.SECONDS)).isTrue();
            return FcmClient.Result.SENT;
        });
        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstWorker = executor.submit(delivery::deliver);
            try {
                assertThat(sendStarted.await(10, TimeUnit.SECONDS)).isTrue();
                executor.submit(delivery::deliver).get(10, TimeUnit.SECONDS);
            } finally {
                releaseSend.countDown();
            }
            firstWorker.get(10, TimeUnit.SECONDS);
        }
        verify(sender).send(token, Map.of("type", "REJECTED", "orderId", String.valueOf(order)), 3600);
        assertThat(state(order)).isEqualTo("SENT");
    }

    private long order(String status) {
        return fixtures.createOrder(member, store, school, status);
    }

    private void publish(Object event) {
        transactions.executeWithoutResult(transaction -> events.publishEvent(event));
    }

    private String state(long orderId) {
        return jdbc.queryForObject("SELECT state FROM fcm_order_notification WHERE order_id = ?", String.class, orderId);
    }
}
