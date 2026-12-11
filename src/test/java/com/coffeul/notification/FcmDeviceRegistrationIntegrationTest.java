package com.coffeul.notification;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FcmDeviceRegistrationIntegrationTest extends AbstractIntegrationTest {
    private static final String REGISTER = "/api/v1/devices/push-token";
    private static final String PASSWORD = "coffee1234";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtAccessTokenService jwt;

    private long school;
    private TestFixtures fixtures;
    private String domain;
    private String token;

    @BeforeEach
    void setup() {
        String unique = UUID.randomUUID().toString();
        fixtures = new TestFixtures(jdbc);
        school = fixtures.createSchool("fcm-" + unique);
        domain = unique + ".test.ac.kr";
        fixtures.createSchoolEmailDomain(school, domain);
        token = unique + ":fcm-Test";
    }

    @Test
    void onlyAnActiveCustomerCanRegisterAValidAndroidFcmToken() throws Exception {
        long active = createCustomer("first");
        long withdrawn = fixtures.createMemberWithPassword(school, "withdrawn@" + domain, PASSWORD, "ACTIVE");
        mvc.perform(delete("/api/v1/members/me").header("Authorization", customerBearer(withdrawn))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("password", PASSWORD))))
                .andExpect(status().isOk());
        String body = json.writeValueAsString(request(token));

        mvc.perform(put(REGISTER).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        register(bearer(new AuthUser(active, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, 1L)), token)
                .andExpect(status().isForbidden());
        register(customerBearer(withdrawn), token).andExpect(status().isForbidden());
        String legacyBearer = customerBearer(active);
        register(legacyBearer, token).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/members/me").header("Authorization", legacyBearer)).andExpect(status().isOk());
        String activeBearer = login("first").bearer();
        assertInvalid(activeBearer, Map.of("pushToken", token, "platform", "ANDROID", "appType", "CUSTOMER"));
        assertInvalid(activeBearer, Map.of("pushToken", token, "tokenType", "FCM", "platform", "IOS", "appType", "CUSTOMER"));
        assertInvalid(activeBearer, request("token with spaces"));
        assertThat(count(token)).isZero();
    }

    @Test
    void registeringAgainUpdatesOwnershipAndKeepsCaseDistinctTokens() throws Exception {
        long first = createCustomer("first");
        long second = createCustomer("second");
        Session firstSession = login("first");
        register(firstSession.bearer(), token).andExpect(status().isOk());
        register(firstSession.bearer(), token).andExpect(status().isOk());
        assertThat(count(token)).isEqualTo(1);
        assertThat(owner(token)).isEqualTo(first);

        String secondToken = token.replace("Test", "test");
        register(firstSession.bearer(), secondToken).andExpect(status().isOk());
        register(login("second").bearer(), token).andExpect(status().isOk());
        assertThat(owner(token)).isEqualTo(second);
        assertThat(owner(secondToken)).isEqualTo(first);
        assertThat(active(token)).isTrue();
        assertThat(active(secondToken)).isTrue();
    }

    @Test
    void logoutDisablesItsFamilyAndDelayedPutCannotRebindAfterAccountSwitch() throws Exception {
        createCustomer("first");
        long second = createCustomer("second");
        Session original = login("first");
        Session rotated = refresh(original);
        Session otherDevice = login("first");
        String otherToken = token + "-other";
        register(rotated.bearer(), token).andExpect(status().isOk());
        register(otherDevice.bearer(), otherToken).andExpect(status().isOk());

        logout(original).andExpect(status().isOk());
        assertThat(active(token)).isFalse();
        assertThat(active(otherToken)).isTrue();

        register(login("second").bearer(), token).andExpect(status().isOk());
        register(rotated.bearer(), token).andExpect(status().isUnauthorized());
        logout(original).andExpect(status().isOk());
        assertThat(owner(token)).isEqualTo(second);
        assertThat(active(token)).isTrue();
    }

    @Test
    void logoutOfOlderFamilyKeepsTheSameCustomersReplacementRegistration() throws Exception {
        long member = createCustomer("first");
        Session original = login("first");
        Session replacement = login("first");
        register(original.bearer(), token).andExpect(status().isOk());
        register(replacement.bearer(), token).andExpect(status().isOk());

        logout(original).andExpect(status().isOk());
        assertThat(owner(token)).isEqualTo(member);
        assertThat(active(token)).isTrue();
        logout(replacement).andExpect(status().isOk());
        assertThat(active(token)).isFalse();
    }

    @Test
    void withdrawalDisablesEveryTokenForTheCustomer() throws Exception {
        long first = createCustomer("first");
        createCustomer("second");
        String otherToken = token + "-other";
        String secondToken = token + "-second-person";
        register(login("first").bearer(), token).andExpect(status().isOk());
        register(login("first").bearer(), otherToken).andExpect(status().isOk());
        register(login("second").bearer(), secondToken).andExpect(status().isOk());

        mvc.perform(delete("/api/v1/members/me").header("Authorization", customerBearer(first))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("password", PASSWORD))))
                .andExpect(status().isOk());

        assertThat(active(token)).isFalse();
        assertThat(active(otherToken)).isFalse();
        assertThat(active(secondToken)).isTrue();
        register(customerBearer(first), token).andExpect(status().isForbidden());
    }

    private ResultActions register(String bearer, String pushToken) throws Exception {
        return mvc.perform(put(REGISTER).header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request(pushToken))));
    }

    private void assertInvalid(String bearer, Map<String, String> body) throws Exception {
        mvc.perform(put(REGISTER).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isBadRequest());
    }

    private Map<String, String> request(String pushToken) {
        return Map.of("pushToken", pushToken, "tokenType", "FCM", "platform", "ANDROID", "appType", "CUSTOMER");
    }

    private ResultActions logout(Session session) throws Exception {
        return mvc.perform(post("/api/v1/auth/logout").header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                        Map.of("refreshToken", session.refreshToken()))));
    }

    private Session login(String name) throws Exception {
        return readSession(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", name + "@" + domain, "password", PASSWORD)))));
    }

    private Session refresh(Session session) throws Exception {
        return readSession(mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("refreshToken", session.refreshToken())))));
    }

    private Session readSession(ResultActions exchange) throws Exception {
        String result = exchange.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var data = json.readTree(result).path("data");
        return new Session("Bearer " + data.path("accessToken").asText(), data.path("refreshToken").asText());
    }

    private long createCustomer(String name) {
        return fixtures.createMemberWithPassword(school, name + "@" + domain, PASSWORD, "ACTIVE");
    }

    private String customerBearer(long id) {
        return bearer(new AuthUser(id, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, school, null));
    }

    private String bearer(AuthUser user) {
        return "Bearer " + jwt.encode(user, Instant.now());
    }

    private int count(String pushToken) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fcm_device WHERE token = ?", Integer.class, pushToken);
    }

    private long owner(String pushToken) {
        return jdbc.queryForObject("SELECT member_id FROM fcm_device WHERE token = ?", Long.class, pushToken);
    }

    private boolean active(String pushToken) {
        return jdbc.queryForObject("SELECT active FROM fcm_device WHERE token = ?", Boolean.class, pushToken);
    }

    private record Session(String bearer, String refreshToken) {
    }
}
