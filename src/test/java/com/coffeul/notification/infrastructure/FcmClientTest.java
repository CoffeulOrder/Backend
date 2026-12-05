package com.coffeul.notification.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.coffeul.notification.infrastructure.FcmClient.Result.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class FcmClientTest {
    private static final String URL = "https://fcm.googleapis.com/v1/projects/test-project/messages:send";
    private static final String TOKEN = "android-registration-placeholder";
    private static final long TTL_SECONDS = 300;
    private static final Map<String, String> DATA = Map.of(
            "type", "READY", "orderId", "123", "storeName", "Test Cafe",
            "pickupNumber", "10", "deadline", "17:30");

    private MockRestServiceServer server;
    private RestClient restClient;
    private FcmClient client;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        restClient = builder.build();
        client = new FcmClient(restClient, new ObjectMapper(), "test-project", () -> "access-placeholder");
    }

    @Test
    void sendsStringDataAndHighPriorityToRegistrationToken() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer access-placeholder"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"message":{
                          "token":"android-registration-placeholder",
                          "data":{"type":"READY","orderId":"123","storeName":"Test Cafe","pickupNumber":"10","deadline":"17:30"},
                          "android":{"priority":"HIGH","ttl":"300s"}
                        }}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("""
                        {"name":"projects/test-project/messages/example"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(client.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(SENT);
        server.verify();
    }

    @Test
    void preparedSenderReadsCredentialsOnceBeforeItsRequests() {
        var credentialReads = new AtomicInteger();
        var reusable = new FcmClient(restClient, new ObjectMapper(), "test-project", () -> {
            credentialReads.incrementAndGet();
            return "access-placeholder";
        });
        server.expect(twice(), requestTo(URL))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer access-placeholder"))
                .andRespond(withSuccess("""
                        {"name":"projects/test-project/messages/example"}
                        """, MediaType.APPLICATION_JSON));

        var sender = reusable.prepare();
        assertThat(credentialReads.get()).isEqualTo(1);
        assertThat(sender.send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(SENT);
        assertThat(sender.send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(SENT);
        assertThat(credentialReads.get()).isEqualTo(1);
        server.verify();
    }

    @Test
    void expiresTokenOnlyWithFcmUnregisteredDetail() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON).body("""
                        {"error":{"status":"NOT_FOUND","details":[{
                          "@type":"type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode":"UNREGISTERED"
                        }]}}
                        """));

        assertThat(client.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(UNREGISTERED);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"error\":{\"status\":\"NOT_FOUND\"}}",
            "{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.ErrorInfo\",\"errorCode\":\"UNREGISTERED\"}]}}",
            "malformed"
    })
    void unrelatedNotFoundResponseDoesNotExpireToken(String body) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON).body(body));

        assertThat(client.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(DROPPED);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403})
    void requestOrPermissionErrorsDoNotExpireToken(int status) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON).body("""
                        {"error":{"status":"FAILED"}}
                        """));

        assertThat(client.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(DROPPED);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 429, 500, 503})
    void retryableErrorsLeaveTokenActive(int status) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.valueOf(status)));

        assertThat(client.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(RETRY);
        server.verify();
    }

    @Test
    void malformedSuccessIsNotMarkedDelivered() {
        server.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThat(client.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(RETRY);
        server.verify();
    }

    @Test
    void disabledClientDoesNotLookUpCredentialsOrSend() {
        var disabled = new FcmClient(restClient, new ObjectMapper(), "", () -> {
            throw new AssertionError("disabled FCM accessed credentials");
        });

        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(DROPPED);
        server.verify();
    }

    @Test
    void unavailableCredentialsProduceRetryWithoutSending() {
        var unavailable = new FcmClient(restClient, new ObjectMapper(), "test-project", () -> {
            throw new IOException("credentials unavailable");
        });

        assertThat(unavailable.prepare().send(TOKEN, DATA, TTL_SECONDS)).isEqualTo(RETRY);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 2_419_201})
    void invalidTtlDoesNotCallFcm(long ttlSeconds) {
        assertThat(client.prepare().send(TOKEN, DATA, ttlSeconds)).isEqualTo(DROPPED);
        server.verify();
    }
}
