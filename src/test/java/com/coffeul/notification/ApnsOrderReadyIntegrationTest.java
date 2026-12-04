package com.coffeul.notification;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.notification.application.ApnsOrderReadyDelivery;
import com.coffeul.notification.infrastructure.ApnsClient;
import com.coffeul.notification.infrastructure.ApnsNotificationRepository;
import com.coffeul.order.api.OrderReadyEvent;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = {"coffeul.notification.apns.enabled=true", "coffeul.notification.apns.environment=SANDBOX",
        "coffeul.notification.apns.interval-ms=3600000"})
class ApnsOrderReadyIntegrationTest extends AbstractIntegrationTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService jwt;
    @Autowired private ApplicationEventPublisher events;
    @Autowired private TransactionTemplate transactions;
    @Autowired private ApnsNotificationRepository registrations;
    @Autowired private ApnsOrderReadyDelivery delivery;
    @Autowired private MockMvc mvc;
    @MockitoBean private ApnsClient client;

    private long school;
    private long member;
    private long other;
    private long merchant;
    private long store;
    private String pushToken;
    private String deviceRequest;
    private TestFixtures fixtures;

    @BeforeEach
    void setup() {
        fixtures = new TestFixtures(jdbc);
        String stamp = UUID.randomUUID().toString();
        school = fixtures.createSchool("apns-" + stamp);
        member = fixtures.createMember(school, "apns-" + stamp + "@test.ac.kr", "ACTIVE");
        other = fixtures.createMember(school, "other-apns-" + stamp + "@test.ac.kr", "ACTIVE");
        merchant = fixtures.createMerchant(String.format("%010d", stamp.hashCode() & 0x7fffffff), BigDecimal.ZERO);
        store = fixtures.createStore(merchant, school, "알림 테스트", "OPEN");
        pushToken = stamp.replace("-", "").repeat(2);
        deviceRequest = "{\"token\":\"" + pushToken + "\",\"environment\":\"SANDBOX\"}";
    }

    @Test
    void registrationAndSharedReadyEventSendExactlyOnceAfterCommit() throws Exception {
        mvc.perform(put("/api/v1/devices/apns-token").contentType("application/json").content(deviceRequest))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/v1/devices/apns-token").header("Authorization", bearer(member))
                        .contentType("application/json").content(deviceRequest))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/v1/devices/apns-token").header("Authorization", bearer(other))
                        .contentType("application/json").content(deviceRequest))
                .andExpect(status().isOk());
        registrations.register(member, pushToken, "PRODUCTION");
        long order = fixtures.createOrder(member, store, school, "MAKING");
        var staff = new AuthUser(1L, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchant);
        String staffBearer = "Bearer " + jwt.encode(staff, Instant.now());
        mvc.perform(post("/api/v1/staff/orders/{id}/ready", order).header("Authorization", staffBearer))
                .andExpect(status().isOk());
        sendReadyEvent(order, false);
        when(client.sendReady(any())).thenReturn(ApnsClient.Result.SENT);
        verifyNoInteractions(client);
        delivery.deliver();
        delivery.deliver();
        verify(client, times(1)).sendReady(argThat(destination -> destination.orderId() == order
                && destination.token().equals(pushToken) && destination.environment().equals("SANDBOX")));
        assertThat(state(order)).isEqualTo("SENT");
    }

    @Test
    void rollbackCreatesNoDeliveryAndChangingTokenOwnerDropsOldOrder() {
        registrations.register(member, pushToken, "SANDBOX");
        long rolledBack = fixtures.createOrder(member, store, school, "READY");
        sendReadyEvent(rolledBack, true);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM apns_ready_notification WHERE order_id = ?", Integer.class, rolledBack)).isZero();

        long order = fixtures.createOrder(member, store, school, "READY");
        sendReadyEvent(order, false);
        registrations.register(other, pushToken, "SANDBOX");
        delivery.deliver();
        verifyNoInteractions(client);
        assertThat(state(order)).isEqualTo("DROPPED");
    }

    @Test
    void transientFailureCanRetryAndApnsUnregisteredDeactivatesTheDevice() {
        registrations.register(member, pushToken, "SANDBOX");
        long order = fixtures.createOrder(member, store, school, "READY");
        sendReadyEvent(order, false);
        when(client.sendReady(any())).thenReturn(ApnsClient.Result.RETRY, ApnsClient.Result.UNREGISTERED);
        delivery.deliver();
        assertThat(state(order)).isEqualTo("QUEUED");
        jdbc.update("UPDATE apns_ready_notification SET available_at = UTC_TIMESTAMP(6) WHERE order_id = ?", order);
        delivery.deliver();
        assertThat(state(order)).isEqualTo("DROPPED");
        assertThat(jdbc.queryForObject("SELECT active FROM apns_device WHERE token = ?", Boolean.class, pushToken)).isFalse();
    }

    private void sendReadyEvent(long order, boolean rollback) {
        transactions.executeWithoutResult(tx -> {
            events.publishEvent(new OrderReadyEvent(order, store, member, (short) 1));
            if (rollback) tx.setRollbackOnly();
        });
    }

    private String bearer(long id) {
        var user = new AuthUser(id, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, school, null);
        return "Bearer " + jwt.encode(user, Instant.now());
    }

    private String state(long order) {
        return jdbc.queryForObject("SELECT state FROM apns_ready_notification WHERE order_id = ?", String.class, order);
    }
}
