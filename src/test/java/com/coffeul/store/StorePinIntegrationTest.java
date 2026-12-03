package com.coffeul.store;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.common.error.BusinessException;
import com.coffeul.store.api.StorePinErrorCode;
import com.coffeul.store.api.StorePinVerificationPort;
import com.coffeul.store.api.StorePinVerificationPort.Scope;
import com.coffeul.store.application.StorePinProofCodec;
import com.coffeul.store.application.StorePinProofCodec.Proof;
import com.coffeul.support.TestFixtures;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StorePinIntegrationTest extends AbstractIntegrationTest {

    private static final String PIN = "/api/v1/staff/stores/{storeId}/pin";
    private static final String PROOFS = "/api/v1/staff/stores/{storeId}/pin/proofs";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private ObjectMapper json;
    @Autowired private StorePinVerificationPort verification;
    @Autowired private StorePinProofCodec codec;

    private long merchantId;
    private long storeId;
    private long otherStoreId;
    private AuthUser ownerUser;
    private AuthUser staffUser;
    private String owner;
    private String staff;
    private String unassignedStaff;
    private String otherOwner;
    private String suspendedOwner;
    private String customer;

    @BeforeEach
    void setUp() {
        TestFixtures fixtures = new TestFixtures(jdbc, Clock.systemUTC());
        String key = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("PIN-" + key);
        int businessNumber = key.hashCode() & 0x0fffffff;
        merchantId = fixtures.createMerchant(String.format("%09d1", businessNumber), new BigDecimal("0.0300"));
        long otherMerchantId = fixtures.createMerchant(String.format("%09d2", businessNumber), new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "PIN 매장", "OPEN");
        otherStoreId = fixtures.createStore(merchantId, schoolId, "PIN 둘째 매장", "OPEN");
        long ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "owner-" + key, "StrongTest123!", "테스트", "ACTIVE");
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "staff-" + key, "StrongTest123!", "테스트", "ACTIVE");
        long unassignedId = fixtures.createStaffAccount(merchantId, "STAFF", "free-" + key, "StrongTest123!", "테스트", "ACTIVE");
        long otherId = fixtures.createStaffAccount(otherMerchantId, "OWNER", "other-" + key, "StrongTest123!", "테스트", "ACTIVE");
        long suspendedId = fixtures.createStaffAccount(merchantId, "OWNER", "stop-" + key, "StrongTest123!", "테스트", "SUSPENDED");
        long memberId = fixtures.createMember(schoolId, key + "@test.ac.kr", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        ownerUser = new AuthUser(ownerId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId);
        staffUser = new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId);
        owner = bearer(ownerUser);
        staff = bearer(staffUser);
        unassignedStaff = bearer(new AuthUser(unassignedId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId));
        otherOwner = bearer(new AuthUser(otherId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, otherMerchantId));
        suspendedOwner = bearer(new AuthUser(suspendedId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId));
        customer = bearer(new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null));
    }

    @Test
    void 설정_전에는_미설정으로_보이고_확인은_PIN004다() throws Exception {
        mvc.perform(get(PIN, storeId).header("Authorization", staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configured").value(false))
                .andExpect(jsonPath("$.data.updatedAt").doesNotExist());
        issue(owner, storeId, "1234", "SALES").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIN004"));
    }

    @Test
    void 사장님만_설정하고_해시로만_저장한다() throws Exception {
        set(staff, storeId, "1234").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_004"));
        set(otherOwner, storeId, "1234").andExpect(status().isForbidden());
        set(suspendedOwner, storeId, "1234").andExpect(status().isForbidden());
        set(customer, storeId, "1234").andExpect(status().isForbidden());
        mvc.perform(put(PIN, storeId).contentType(MediaType.APPLICATION_JSON).content("{\"pin\":\"1234\"}"))
                .andExpect(status().isUnauthorized());
        assertThat(count("SELECT COUNT(*) FROM store_pin WHERE store_id = ?", storeId)).isZero();

        set(owner, storeId, "1234").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configured").value(true))
                .andExpect(jsonPath("$.data.updatedAt").isNotEmpty());
        String hash = jdbc.queryForObject("SELECT pin_hash FROM store_pin WHERE store_id = ?", String.class, storeId);
        assertThat(hash).startsWith("$2").doesNotContain("1234");
        mvc.perform(get(PIN, storeId).header("Authorization", staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.configured").value(true));
        // 같은 사업자의 다른 매장은 따로다.
        mvc.perform(get(PIN, otherStoreId).header("Authorization", owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.configured").value(false));
    }

    @Test
    void 숫자_4에서_6자리만_받는다() throws Exception {
        for (String bad : new String[]{"123", "1234567", "12a4", "１２３４", " 1234", ""}) {
            set(owner, storeId, bad).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
        }
        mvc.perform(put(PIN, storeId).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        set(owner, storeId, "0000").andExpect(status().isOk());
        set(owner, storeId, "123456").andExpect(status().isOk());
    }

    @Test
    void 없는_매장은_404다() throws Exception {
        mvc.perform(get(PIN, 999_999_999L).header("Authorization", owner)).andExpect(status().isNotFound());
        set(owner, 999_999_999L, "1234").andExpect(status().isNotFound());
        issue(owner, 999_999_999L, "1234", "SALES").andExpect(status().isNotFound());
    }

    @Test
    void 사장님과_배정_직원이_확인하고_증명을_받는다() throws Exception {
        set(owner, storeId, "4321").andExpect(status().isOk());
        issue(staff, storeId, "4321", "SALES").andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.proof").isNotEmpty())
                .andExpect(jsonPath("$.data.scope").value("SALES"))
                .andExpect(jsonPath("$.data.expiresAt").isNotEmpty());
        issue(owner, storeId, "4321", "MENU_WRITE").andExpect(status().isOk());
        issue(unassignedStaff, storeId, "4321", "SALES").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_004"));
        issue(otherOwner, storeId, "4321", "SALES").andExpect(status().isForbidden());
        issue(customer, storeId, "4321", "SALES").andExpect(status().isForbidden());
        issue(owner, storeId, "4321", "ORDERS").andExpect(status().isBadRequest());
        mvc.perform(post(PROOFS, storeId).header("Authorization", owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"pin\":\"4321\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void 틀린_PIN은_PIN003이고_여러_번_틀려도_잠기지_않는다() throws Exception {
        set(owner, storeId, "4321").andExpect(status().isOk());
        for (int i = 0; i < 8; i++) {
            issue(staff, storeId, "0000", "SALES").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("PIN003"));
        }
        issue(staff, storeId, "43210", "SALES").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN003"));
        issue(staff, storeId, "abcd", "SALES").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN003"));
        issue(staff, storeId, "4321", "SALES").andExpect(status().isOk());
    }

    @Test
    void 증명은_발급받은_계정_매장_범위에서만_통한다() throws Exception {
        set(owner, storeId, "4321").andExpect(status().isOk());
        set(owner, otherStoreId, "4321").andExpect(status().isOk());
        String proof = proofOf(issue(staff, storeId, "4321", "SALES"));

        assertThatCode(() -> verification.requireProof(staffUser, storeId, Scope.SALES, proof)).doesNotThrowAnyException();
        assertInvalid(() -> verification.requireProof(staffUser, storeId, Scope.MENU_WRITE, proof));
        assertInvalid(() -> verification.requireProof(ownerUser, storeId, Scope.SALES, proof));
        assertInvalid(() -> verification.requireProof(staffUser, otherStoreId, Scope.SALES, proof));
        assertInvalid(() -> verification.requireProof(staffUser, storeId, Scope.SALES, proof + "x"));
        assertInvalid(() -> verification.requireProof(staffUser, storeId, Scope.SALES, null));
        assertInvalid(() -> verification.requireProof(staffUser, storeId, Scope.SALES, ""));
        AuthUser memberWithSameId = new AuthUser(staffUser.id(), AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, 1L, null);
        assertInvalid(() -> verification.requireProof(memberWithSameId, storeId, Scope.SALES, proof));
    }

    @Test
    void 만료된_증명은_통하지_않는다() throws Exception {
        set(owner, storeId, "4321").andExpect(status().isOk());
        String valid = codec.encode(new Proof(staffUser.id(), storeId, Scope.SALES, 1, Instant.now().plusSeconds(60)));
        String expired = codec.encode(new Proof(staffUser.id(), storeId, Scope.SALES, 1, Instant.now().minusSeconds(1)));
        assertThatCode(() -> verification.requireProof(staffUser, storeId, Scope.SALES, valid)).doesNotThrowAnyException();
        assertInvalid(() -> verification.requireProof(staffUser, storeId, Scope.SALES, expired));
    }

    @Test
    void PIN을_바꾸면_이전_증명이_폐기된다() throws Exception {
        set(owner, storeId, "4321").andExpect(status().isOk());
        String before = proofOf(issue(staff, storeId, "4321", "SALES"));
        assertThatCode(() -> verification.requireProof(staffUser, storeId, Scope.SALES, before)).doesNotThrowAnyException();

        set(owner, storeId, "9876").andExpect(status().isOk());
        assertThat(count("SELECT pin_version FROM store_pin WHERE store_id = ?", storeId)).isEqualTo(2);
        assertInvalid(() -> verification.requireProof(staffUser, storeId, Scope.SALES, before));
        issue(staff, storeId, "4321", "SALES").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PIN003"));
        String after = proofOf(issue(staff, storeId, "9876", "SALES"));
        assertThatCode(() -> verification.requireProof(staffUser, storeId, Scope.SALES, after)).doesNotThrowAnyException();
    }

    @Test
    void 설정된_적_없는_매장의_증명은_통하지_않는다() {
        String forgedVersionZero = codec.encode(new Proof(staffUser.id(), storeId, Scope.SALES, 0, Instant.now().plusSeconds(60)));
        assertInvalid(() -> verification.requireProof(staffUser, storeId, Scope.SALES, forgedVersionZero));
    }

    private void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.errorCode()).isEqualTo(StorePinErrorCode.INVALID_PROOF));
    }

    private ResultActions set(String auth, long store, String pin) throws Exception {
        return mvc.perform(put(PIN, store).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("pin", pin))));
    }

    private ResultActions issue(String auth, long store, String pin, String scope) throws Exception {
        return mvc.perform(post(PROOFS, store).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("pin", pin, "scope", scope))));
    }

    private String proofOf(ResultActions result) throws Exception {
        String body = result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("data").path("proof").asText();
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private String bearer(AuthUser user) {
        return "Bearer " + tokens.encode(user, Instant.now());
    }
}
