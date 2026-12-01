package com.coffeul.member;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.member.application.NicknameService;
import com.coffeul.support.MailTestConfig;
import com.coffeul.support.RecordingMailSender;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SM-3(회원가입) 엔드투엔드 검증 — REQ-U-001 · 002 · 003, REQ-EV-005.
 * 인증 토큰은 SM-1 → SM-2를 실제로 거쳐서 받는다 (가짜 메일 어댑터에서 코드를 꺼냄).
 */
@Import(MailTestConfig.class)
class MemberRegisterIntegrationTest extends AbstractIntegrationTest {

    private static final String TERMS_VERSION = "2026-10-01";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private RecordingMailSender mailSender;
    @MockitoSpyBean
    private NicknameService nicknames;

    private TestFixtures fixtures;
    private long schoolId;
    private String email;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbcTemplate);
        mailSender.reset();
        String unique = UUID.randomUUID().toString().substring(0, 8);
        schoolId = fixtures.createSchool("테스트대학교-" + unique);
        String domain = "s" + unique + ".test.ac.kr";
        fixtures.createSchoolEmailDomain(schoolId, domain);
        email = "student@" + domain;
    }

    @Test
    void 가입하면_회원_약관_로그인_토큰이_한번에_만들어진다() throws Exception {
        String token = issueVerificationToken("SIGNUP");

        MvcResult result = mockMvc.perform(registerRequest(token, "김초기", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value(201))
                .andExpect(jsonPath("$.message").value("가입을 환영해요."))
                .andExpect(jsonPath("$.data.name").value("김초기"))
                .andExpect(jsonPath("$.data.nickname").value("김초기"))
                // 이메일은 요청에 없다 — 인증 토큰에 묶인 것을 쓴다.
                .andExpect(jsonPath("$.data.email").value(email))
                .andExpect(jsonPath("$.data.school.schoolId").value(schoolId))
                .andExpect(jsonPath("$.data.expiresIn").value(3600))
                .andReturn();

        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        long memberId = data.path("memberId").asLong();
        assertThat(data.path("accessToken").asText()).isNotBlank();
        assertThat(data.path("refreshToken").asText()).startsWith("rt_");

        assertThat(fixtures.countMembersByEmail(email)).isEqualTo(1);
        assertThat(fixtures.countTermsAgreements(memberId)).isEqualTo(2);
        assertThat(fixtures.countActiveRefreshTokensBySubject("MEMBER", memberId)).isEqualTo(1);
        // 인증 토큰은 한 번 쓰면 끝 (REQ-EV-005).
        assertThat(fixtures.consumedAtOf(email)).isNotNull();
    }

    @Test
    void 가입한_계정으로_바로_로그인된다() throws Exception {
        String token = issueVerificationToken("SIGNUP");
        mockMvc.perform(registerRequest(token, "김로그인", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("email", email, "password", "coffee1234"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.member.nickname").value("김로그인"));
    }

    @Test
    void 닉네임이_없으면_C001() throws Exception {
        String token = issueVerificationToken("SIGNUP");

        mockMvc.perform(registerRequest(token, "  ", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("nickname"));

        assertThat(fixtures.countMembersByEmail(email)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"가나다라마바사아자", "abcdefghi", "012345678", "김Min12345", "김민수123456"})
    void nineCharacterNicknamesAreAccepted(String name) throws Exception {
        assertThat(name).hasSize(9);
        String token = issueVerificationToken("SIGNUP");

        MvcResult response = mockMvc.perform(registerRequest(token, name, "coffee1234", bothTermsAgreed()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value(name))
                .andReturn();

        long memberId = objectMapper.readTree(response.getResponse().getContentAsString())
                .path("data").path("memberId").asLong();
        assertThat(jdbcTemplate.queryForObject("SELECT nickname FROM member WHERE id = ?", String.class, memberId))
                .isEqualTo(name);
        assertThat(jdbcTemplate.queryForObject("SELECT name FROM member WHERE id = ?", String.class, memberId)).isNull();
        assertThat(fixtures.consumedAtOf(email)).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"아자차카타파하가나다", "klmnopqrst", "9876543210", "이Min123456", "박지현1234567"})
    void tenCharacterNicknamesDoNotConsumeVerificationToken(String name) throws Exception {
        assertThat(name).hasSize(10);
        String token = issueVerificationToken("SIGNUP");

        mockMvc.perform(registerRequest(token, name, "coffee1234", bothTermsAgreed()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("nickname"))
                .andExpect(jsonPath("$.errors[0].reason").value("닉네임은 9자 이하로 입력해주세요."));

        assertThat(fixtures.countMembersByEmail(email)).isZero();
        assertThat(fixtures.consumedAtOf(email)).isNull();

        // 입력 오류를 고쳐 제출할 때 이메일 인증을 다시 요구하지 않는다.
        String correctedName = name.substring(0, 9);
        mockMvc.perform(registerRequest(token, correctedName, "coffee1234", bothTermsAgreed()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value(correctedName));
        assertThat(fixtures.countMembersByEmail(email)).isEqualTo(1);
        assertThat(fixtures.consumedAtOf(email)).isNotNull();
    }

    @Test
    void existingLongNameRemainsReadableAfterSignupLimitChange() throws Exception {
        String legacyName = "가".repeat(20);
        long memberId = fixtures.createMemberWithPassword(schoolId, email, "coffee1234", "ACTIVE");
        jdbcTemplate.update("UPDATE member SET name = ? WHERE id = ?", legacyName, memberId);

        MvcResult response = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "password", "coffee1234"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.member.name").value(legacyName))
                .andReturn();
        String accessToken = objectMapper.readTree(response.getResponse().getContentAsString())
                .path("data").path("accessToken").asText();

        mockMvc.perform(get("/api/v1/members/me").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value(legacyName));
    }

    @Test
    void nicknameValidationUsesNormalizedUniqueNamesAndRejectsForbiddenInput() throws Exception {
        validateNickname("커피!").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
        validateNickname("커피씨발").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
        validateNickname("Ｃｏｆｆｅｅ１").andExpect(status().isOk());

        String token = issueVerificationToken("SIGNUP");
        mockMvc.perform(registerRequest(token, "Ｃｏｆｆｅｅ１", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.nickname").value("Coffee1"));
        validateNickname("coffee1").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("U006"));
    }

    private ResultActions validateNickname(String nickname) throws Exception {
        return mockMvc.perform(post("/api/v1/members/nickname/validate").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("nickname", nickname))));
    }

    @Test
    void concurrentSignupUsesTheDatabaseNicknameConstraintAndLeavesLosingProofUsable() throws Exception {
        String secondEmail = "second" + email.substring(email.indexOf('@'));
        List<String> proofs = List.of(issueVerificationToken("SIGNUP"), issueVerificationToken(secondEmail, "SIGNUP"));
        String nickname = "동시별명";
        CyclicBarrier afterAvailability = new CyclicBarrier(2);
        doAnswer(call -> {
            String checked = (String) call.callRealMethod();
            afterAvailability.await(10, TimeUnit.SECONDS);
            return checked;
        }).when(nicknames).validateAvailable(nickname);

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> registerReply(proofs.get(0), nickname));
            var second = pool.submit(() -> registerReply(proofs.get(1), nickname));
            var results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertThat(results.stream().map(result -> result.getResponse().getStatus()).toList())
                    .containsExactlyInAnyOrder(201, 409);
            int losingIndex = results.get(0).getResponse().getStatus() == 409 ? 0 : 1;
            assertThat(objectMapper.readTree(results.get(losingIndex).getResponse().getContentAsString()).path("code").asText())
                    .isEqualTo("U006");
            assertThat(registerReply(proofs.get(losingIndex), "재시도별명").getResponse().getStatus()).isEqualTo(201);
        }
    }

    private MvcResult registerReply(String token, String nickname) throws Exception {
        return mockMvc.perform(registerRequest(token, nickname, "coffee1234", bothTermsAgreed())).andReturn();
    }

    @Test
    void 비밀번호가_규칙에_맞지_않으면_U002() throws Exception {
        String token = issueVerificationToken("SIGNUP");

        mockMvc.perform(registerRequest(token, "김학생", "coffee", bothTermsAgreed()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("U002"));

        assertThat(fixtures.countMembersByEmail(email)).isZero();
        // 규칙 위반으로 막혔으면 인증 토큰은 아직 살아 있어야 한다 — 다시 제출할 수 있어야 하니까.
        assertThat(fixtures.consumedAtOf(email)).isNull();
    }

    @Test
    void 필수_약관에_동의하지_않으면_U003() throws Exception {
        String token = issueVerificationToken("SIGNUP");
        List<Map<String, Object>> onlyService = List.of(agreement("SERVICE", true), agreement("PRIVACY", false));

        mockMvc.perform(registerRequest(token, "김학생", "coffee1234", onlyService))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("U003"));

        assertThat(fixtures.countMembersByEmail(email)).isZero();
        assertThat(fixtures.consumedAtOf(email)).isNull();
    }

    @Test
    void 인증_토큰이_이미_쓰였으면_EV008() throws Exception {
        String token = issueVerificationToken("SIGNUP");
        mockMvc.perform(registerRequest(token, "김재사용", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isCreated());

        mockMvc.perform(registerRequest(token, "다른학생", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EV008"));

        assertThat(fixtures.countMembersByEmail(email)).isEqualTo(1);
    }

    @Test
    void 없는_인증_토큰이면_EV008() throws Exception {
        mockMvc.perform(registerRequest("evt_존재하지않는토큰", "김학생", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EV008"));
    }

    @Test
    void 비밀번호_재설정용_토큰으로는_가입할_수_없다() throws Exception {
        // 용도가 섞이지 않는다 (REQ-EV-005). 재설정 토큰을 받으려면 이미 가입돼 있어야 해서 회원을 먼저 만든다.
        fixtures.createMemberWithPassword(schoolId, email, "coffee1234", "ACTIVE");
        String resetToken = issueVerificationToken("PASSWORD_RESET");

        mockMvc.perform(registerRequest(resetToken, "김학생", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EV008"));
    }

    @Test
    void 인증_토큰을_받은_뒤_같은_이메일로_먼저_가입되면_U001() throws Exception {
        String token = issueVerificationToken("SIGNUP");
        // 토큰을 들고 있는 사이에 다른 경로로 같은 이메일이 가입된 상황.
        fixtures.createMember(schoolId, email, "ACTIVE");

        mockMvc.perform(registerRequest(token, "김학생", "coffee1234", bothTermsAgreed()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("U001"));

        assertThat(fixtures.countMembersByEmail(email)).isEqualTo(1);
    }

    @Test
    void 약관_종류가_정해진_값이_아니면_C001() throws Exception {
        String token = issueVerificationToken("SIGNUP");
        List<Map<String, Object>> weird = List.of(agreement("MARKETING", true), agreement("PRIVACY", true));

        mockMvc.perform(registerRequest(token, "김학생", "coffee1234", weird))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
    }

    // ---------- 헬퍼 ----------

    /** SM-1 → SM-2를 실제로 거쳐 인증 토큰을 받는다. */
    private String issueVerificationToken(String purpose) throws Exception {
        return issueVerificationToken(email, purpose);
    }

    private String issueVerificationToken(String address, String purpose) throws Exception {
        mockMvc.perform(post("/api/v1/verifications/email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", address, "purpose", purpose))))
                .andExpect(status().isOk());

        MvcResult confirm = mockMvc.perform(post("/api/v1/verifications/email/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("email", address, "purpose", purpose, "code", mailSender.lastCode))))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(confirm.getResponse().getContentAsString())
                .path("data").path("verificationToken").asText();
    }

    private List<Map<String, Object>> bothTermsAgreed() {
        return List.of(agreement("SERVICE", true), agreement("PRIVACY", true));
    }

    private Map<String, Object> agreement(String type, boolean agreed) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", type);
        map.put("version", TERMS_VERSION);
        map.put("agreed", agreed);
        return map;
    }

    private MockHttpServletRequestBuilder registerRequest(String verificationToken, String name, String password,
                                                           List<Map<String, Object>> agreements) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("verificationToken", verificationToken);
        body.put("nickname", name);
        body.put("password", password);
        body.put("agreements", agreements);
        return post("/api/v1/members")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
    }
}
