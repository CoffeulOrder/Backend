package com.coffeul.notification.infrastructure;

import com.coffeul.notification.infrastructure.ApnsNotificationRepository.Destination;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "coffeul.notification.apns.enabled", havingValue = "true")
public class ApnsClient {
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2)
            .connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final PrivateKey signingKey;
    private final String keyId;
    private final String teamId;
    private final String topic;
    private Instant renewAt = Instant.EPOCH;
    private String jwt;

    public ApnsClient(ObjectMapper json,
            @Value("${coffeul.notification.apns.key-id:}") String keyId,
            @Value("${coffeul.notification.apns.team-id:}") String teamId,
            @Value("${coffeul.notification.apns.topic:}") String topic,
            @Value("${coffeul.notification.apns.private-key:}") String privateKey) {
        if (keyId.isBlank() || teamId.isBlank() || topic.isBlank() || privateKey.isBlank()) {
            throw new IllegalStateException("APNs provider configuration is incomplete");
        }
        this.json = json;
        this.keyId = keyId;
        this.teamId = teamId;
        this.topic = topic;
        this.signingKey = decodeKey(privateKey);
    }

    private static PrivateKey decodeKey(String value) {
        try {
            String base64 = value.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
            return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            throw new IllegalStateException("APNs signing key is invalid");
        }
    }

    public Result sendReady(Destination destination) {
        String host = "PRODUCTION".equals(destination.environment()) ? "api.push.apple.com" : "api.sandbox.push.apple.com";
        UUID messageId = UUID.nameUUIDFromBytes(("ormo-ready-" + destination.id()).getBytes(StandardCharsets.UTF_8));
        try {
            String payload = json.writeValueAsString(Map.of("aps", Map.of("alert", Map.of(
                    "title", "음료가 준비됐어요", "body", "앱에서 주문 내역을 확인해 주세요."), "sound", "default")));
            var request = HttpRequest.newBuilder(URI.create("https://" + host + "/3/device/" + destination.token()))
                    .timeout(Duration.ofSeconds(5))
                    .header("authorization", "bearer " + providerToken())
                    .header("content-type", "application/json")
                    .header("apns-topic", topic)
                    .header("apns-push-type", "alert")
                    .header("apns-id", messageId.toString())
                    .header("apns-collapse-id", "ready-" + destination.orderId())
                    .header("apns-expiration", Long.toString(destination.expiresAt().getEpochSecond()))
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return switch (response.statusCode()) {
                case 200 -> Result.SENT;
                case 410 -> Result.UNREGISTERED;
                case 403, 429, 500, 503 -> Result.RETRY;
                default -> Result.DROPPED;
            };
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return Result.RETRY;
        } catch (IOException error) {
            return Result.RETRY;
        }
    }

    private synchronized String providerToken() {
        Instant now = Instant.now();
        if (!renewAt.isAfter(now)) {
            jwt = Jwts.builder().header().keyId(keyId).and().issuer(teamId).issuedAt(Date.from(now))
                    .signWith(signingKey, Jwts.SIG.ES256).compact();
            renewAt = now.plus(Duration.ofMinutes(45));
        }
        return jwt;
    }

    public enum Result { SENT, UNREGISTERED, RETRY, DROPPED }
}
