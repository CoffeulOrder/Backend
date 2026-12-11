package com.coffeul.notification.infrastructure;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

@Component
public class FcmClient {
    private static final Logger log = LoggerFactory.getLogger(FcmClient.class);
    private static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
    private static final String FCM_ERROR = "type.googleapis.com/google.firebase.fcm.v1.FcmError";
    private static final String FCM_HOST = "https://fcm.googleapis.com";
    private static final long MAX_TTL_SECONDS = Duration.ofDays(28).toSeconds();

    private final RestClient client;
    private final ObjectMapper json;
    private final String projectId;
    private final AccessTokenProvider accessTokens;

    @Autowired
    public FcmClient(RestClient.Builder builder, ObjectMapper json,
                     @Value("${coffeul.notification.fcm.project-id:${COFFEUL_NOTIFICATION_FCM_PROJECT_ID:}}")
                     String projectId) {
        this(builder.requestFactory(requestFactory()).build(), json, projectId, new ApplicationDefaultAccessTokens());
    }

    FcmClient(RestClient client, ObjectMapper json, String projectId, AccessTokenProvider accessTokens) {
        this.client = client;
        this.json = json;
        this.projectId = projectId.strip();
        this.accessTokens = accessTokens;
    }

    public boolean enabled() {
        return !projectId.isEmpty();
    }

    public Sender prepare() {
        if (!enabled()) return (token, data, ttlSeconds) -> Result.DROPPED;
        try {
            String accessToken = accessTokens.value();
            return (token, data, ttlSeconds) -> send(accessToken, token, data, ttlSeconds);
        } catch (IOException error) {
            log.warn("FCM credentials could not be loaded");
            return (token, data, ttlSeconds) -> Result.RETRY;
        }
    }

    private Result send(String accessToken, String token, Map<String, String> data, long ttlSeconds) {
        if (ttlSeconds < 0 || ttlSeconds > MAX_TTL_SECONDS) return Result.DROPPED;
        try {
            // RestClient logs the body object's string form at DEBUG.
            byte[] payload = json.writeValueAsBytes(Map.of("message", Map.of(
                    "token", token, "data", data, "android", Map.of("priority", "HIGH", "ttl", ttlSeconds + "s"))));
            return client.post().uri(FCM_HOST + "/v1/projects/{projectId}/messages:send", projectId)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .exchange((request, response) -> classify(response.getStatusCode().value(), response.getBody()));
        } catch (JsonProcessingException error) {
            log.warn("FCM payload could not be encoded");
            return Result.DROPPED;
        } catch (RestClientException error) {
            log.warn("FCM request could not be completed");
            return Result.RETRY;
        }
    }

    private Result classify(int status, InputStream body) throws IOException {
        if (status >= 200 && status < 300) {
            if (readResponse(body).path("name").asText("").startsWith("projects/")) return Result.SENT;
            log.warn("FCM returned an invalid success response");
            return Result.RETRY;
        }
        if (status == 404) {
            for (JsonNode detail : readResponse(body).at("/error/details")) {
                if (FCM_ERROR.equals(detail.path("@type").asText())
                        && "UNREGISTERED".equals(detail.path("errorCode").asText())) {
                    return Result.UNREGISTERED;
                }
            }
        }
        log.warn("FCM returned HTTP {}", status);
        return status == 401 || status == 408 || status == 429 || status >= 500 ? Result.RETRY : Result.DROPPED;
    }

    private JsonNode readResponse(InputStream body) throws IOException {
        try {
            var response = json.readTree(body);
            return response == null ? json.missingNode() : response;
        } catch (JsonProcessingException error) {
            return json.missingNode();
        }
    }

    private static JdkClientHttpRequestFactory requestFactory() {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }

    @FunctionalInterface
    public interface Sender {
        Result send(String token, Map<String, String> data, long ttlSeconds);
    }

    @FunctionalInterface
    interface AccessTokenProvider {
        String value() throws IOException;
    }

    private static final class ApplicationDefaultAccessTokens implements AccessTokenProvider {
        private GoogleCredentials credentials;

        @Override
        public synchronized String value() throws IOException {
            if (credentials == null) credentials = GoogleCredentials.getApplicationDefault().createScoped(SCOPE);
            credentials.refreshIfExpired();
            var token = credentials.getAccessToken();
            if (token == null || token.getTokenValue().isBlank()) throw new IOException("Missing FCM access token");
            return token.getTokenValue();
        }
    }

    public enum Result { SENT, UNREGISTERED, RETRY, DROPPED }
}
