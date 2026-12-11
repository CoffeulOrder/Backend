package com.coffeul.store;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StaffTemporaryPasswordIntegrationTest extends AbstractIntegrationTest {

    private static final String LOGIN = "/api/v1/auth/staff/login";
    private static final String REFRESH = "/api/v1/auth/refresh";
    private static final String LOGOUT = "/api/v1/auth/logout";
    private static final String CHANGE = "/api/v1/staff/me/password";
    private static final String RESET = "/api/v1/staff/accounts/{id}/temporary-password";
    private static final String ORIGINAL = "StrongTest123!";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private ObjectMapper json;

    private long merchantId;
    private long ownerId;
    private long staffId;
    private long otherMerchantStaffId;
    private String ownerLogin;
    private String staffLogin;
    private String owner;
    private String staff;
    private String otherOwner;

    @BeforeEach
    void setUp() {
        TestFixtures fixtures = new TestFixtures(jdbc, Clock.systemUTC());
        String key = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("임시비번-" + key);
        int businessNumber = key.hashCode() & 0x0fffffff;
        merchantId = fixtures.createMerchant(String.format("%09d1", businessNumber), new BigDecimal("0.0300"));
        long otherMerchantId = fixtures.createMerchant(String.format("%09d2", businessNumber), new BigDecimal("0.0300"));
        long storeId = fixtures.createStore(merchantId, schoolId, "임시비번 매장", "OPEN");
        ownerLogin = "owner-" + key;
        staffLogin = "staff-" + key;
        ownerId = fixtures.createStaffAccount(merchantId, "OWNER", ownerLogin, ORIGINAL, "테스트", "ACTIVE");
        staffId = fixtures.createStaffAccount(merchantId, "STAFF", staffLogin, ORIGINAL, "테스트", "ACTIVE");
        long otherOwnerId = fixtures.createStaffAccount(otherMerchantId, "OWNER", "other-" + key, ORIGINAL, "테스트", "ACTIVE");
        otherMerchantStaffId = fixtures.createStaffAccount(otherMerchantId, "STAFF", "otherstaff-" + key, ORIGINAL, "테스트", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        owner = bearer(ownerId, merchantId, AuthUser.Role.OWNER);
        staff = bearer(staffId, merchantId, AuthUser.Role.STAFF);
        otherOwner = bearer(otherOwnerId, otherMerchantId, AuthUser.Role.OWNER);
    }

    @Test
    void 기존_계정은_임시가_아니다() throws Exception {
        login(staffLogin, ORIGINAL).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.staff.temporaryPassword").value(false));
        login(ownerLogin, ORIGINAL).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.staff.temporaryPassword").value(false));
    }

    @Test
    void 초기화하면_임시로_로그인되고_바꾸면_해제된다() throws Exception {
        String oldRefresh = data(login(staffLogin, ORIGINAL)).path("refreshToken").asText();

        JsonNode issued = data(mvc.perform(post(RESET, staffId).header("Authorization", owner))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.staffAccountId").value(staffId))
                .andExpect(jsonPath("$.data.loginId").value(staffLogin)));
        String temporary = issued.path("password").asText();
        assertThat(temporary).hasSize(10);
        assertThat(flag(staffId)).isTrue();
        String hash = jdbc.queryForObject("SELECT password_hash FROM staff_account WHERE id = ?", String.class, staffId);
        assertThat(hash).startsWith("$2").doesNotContain(temporary);

        // 초기화 전 비밀번호와 세션은 더 이상 통하지 않는다.
        login(staffLogin, ORIGINAL).andExpect(status().isUnauthorized());
        refresh(oldRefresh).andExpect(status().isUnauthorized());

        JsonNode temporarySession = data(login(staffLogin, temporary)
                .andExpect(jsonPath("$.data.staff.temporaryPassword").value(true)));
        String temporaryRefresh = temporarySession.path("refreshToken").asText();
        String temporaryAccess = "Bearer " + temporarySession.path("accessToken").asText();

        change(temporaryAccess, temporary, "NewPass2026")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist());
        assertThat(flag(staffId)).isFalse();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM refresh_token
                WHERE subject_type = 'STAFF' AND subject_id = ? AND revoked_at IS NULL
                """, Integer.class, staffId)).isZero();

        refresh(temporaryRefresh).andExpect(status().isUnauthorized());
        mvc.perform(post(LOGOUT).header("Authorization", temporaryAccess).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("refreshToken", temporaryRefresh))))
                .andExpect(status().isOk());
        login(staffLogin, temporary).andExpect(status().isUnauthorized());
        login(staffLogin, "NewPass2026").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.staff.temporaryPassword").value(false));
    }

    @Test
    void 초기화는_로그인_대기도_풀어준다() throws Exception {
        for (int i = 0; i < 5; i++) {
            login(staffLogin, "wrong-password-1");
        }
        String temporary = data(mvc.perform(post(RESET, staffId).header("Authorization", owner))).path("password").asText();
        login(staffLogin, temporary).andExpect(status().isOk());
    }

    @Test
    void 사장님만_같은_사업자의_직원을_초기화한다() throws Exception {
        mvc.perform(post(RESET, staffId).header("Authorization", staff)).andExpect(status().isForbidden());
        mvc.perform(post(RESET, staffId).header("Authorization", otherOwner))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("STF004"));
        mvc.perform(post(RESET, otherMerchantStaffId).header("Authorization", owner)).andExpect(status().isNotFound());
        mvc.perform(post(RESET, 999_999_999L).header("Authorization", owner)).andExpect(status().isNotFound());
        // 사장님 계정(본인 포함)은 이 API로 초기화하지 않는다.
        mvc.perform(post(RESET, ownerId).header("Authorization", owner)).andExpect(status().isForbidden());
        mvc.perform(post(RESET, staffId)).andExpect(status().isUnauthorized());
        assertThat(flag(staffId)).isFalse();
        login(staffLogin, ORIGINAL).andExpect(status().isOk());
    }

    @Test
    void 비밀번호_변경은_현재_비밀번호와_규칙을_확인한다() throws Exception {
        change(staff, "wrong-password-1", "NewPass2026").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("STF001"));
        change(staff, ORIGINAL, "short1").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("STF002"));
        change(staff, ORIGINAL, "onlyletters").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("STF002"));
        change(staff, ORIGINAL, ORIGINAL).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("STF003"));
        mvc.perform(post(CHANGE).header("Authorization", staff).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + ORIGINAL + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(post(CHANGE).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", ORIGINAL, "newPassword", "NewPass2026"))))
                .andExpect(status().isUnauthorized());
        login(staffLogin, ORIGINAL).andExpect(status().isOk());

        // 사장님도 자기 비밀번호를 바꿀 수 있다.
        change(owner, ORIGINAL, "OwnerPass2026").andExpect(status().isOk());
        login(ownerLogin, "OwnerPass2026").andExpect(status().isOk());
    }

    @Test
    void 정지된_계정의_토큰으로는_바꿀_수_없다() throws Exception {
        jdbc.update("UPDATE staff_account SET status = 'INACTIVE' WHERE id = ?", staffId);
        change(staff, ORIGINAL, "NewPass2026").andExpect(status().isUnauthorized());
    }

    @Test
    void 로그인과_비밀번호_변경은_같은_재시도_대기를_적용한다() throws Exception {
        for (int attempt = 0; attempt < 4; attempt++) {
            login(staffLogin, "wrong-password-1").andExpect(status().isUnauthorized());
        }

        change(staff, "wrong-password-1", "NewPass2026").andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value("STF005"))
                .andExpect(jsonPath("$.data.retryAfterSeconds").isNumber());
        change(staff, ORIGINAL, "NewPass2026").andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value("STF005"));
        login(staffLogin, ORIGINAL).andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value("AUTH_002"));
        assertThat(jdbc.queryForObject("SELECT failed_login_count FROM staff_account WHERE id = ?",
                Integer.class, staffId)).isEqualTo(5);

        jdbc.update("UPDATE staff_account SET locked_until = DATE_SUB(UTC_TIMESTAMP(), INTERVAL 1 MINUTE) WHERE id = ?", staffId);
        change(staff, ORIGINAL, "NewPass2026").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT failed_login_count FROM staff_account WHERE id = ?",
                Integer.class, staffId)).isZero();
        login(staffLogin, "NewPass2026").andExpect(status().isOk());
    }

    private ResultActions login(String loginId, String password) throws Exception {
        return mvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("loginId", loginId, "password", password))));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(post(REFRESH).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("refreshToken", refreshToken))));
    }

    private ResultActions change(String auth, String current, String next) throws Exception {
        return mvc.perform(post(CHANGE).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", current, "newPassword", next))));
    }

    private JsonNode data(ResultActions result) throws Exception {
        String body = result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("data");
    }

    private boolean flag(long accountId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT password_temporary FROM staff_account WHERE id = ?", Boolean.class, accountId));
    }

    private String bearer(long id, long merchant, AuthUser.Role role) {
        return "Bearer " + tokens.encode(new AuthUser(id, AuthUser.SubjectType.STAFF, role, null, merchant), Instant.now());
    }
}
