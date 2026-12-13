package com.coffeul.auth;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.StudentTerm;
import com.coffeul.auth.infrastructure.TokenHasher;
import com.coffeul.support.TestFixtures;
import com.coffeul.verification.api.VerificationPurpose;
import com.coffeul.verification.application.VerificationMailSender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StudentTermIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "coffee1234";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @MockitoBean private VerificationMailSender mail;

    private long memberId;
    private String email;

    @BeforeEach
    void setUp() {
        String unique = UUID.randomUUID().toString();
        TestFixtures fixtures = new TestFixtures(jdbc);
        long schoolId = fixtures.createSchool("학기 인증-" + unique);
        String domain = "student-" + unique + ".test.ac.kr";
        fixtures.createSchoolEmailDomain(schoolId, domain);
        email = "member@" + domain;
        memberId = fixtures.createMemberWithPassword(schoolId, email, PASSWORD, "ACTIVE");
    }

    @Test
    void 학기_경계에_기존_refresh가_만료되고_새_발급과_갱신은_같은_기한을_쓴다() throws Exception {
        StudentTerm term = StudentTerm.at(Instant.now());
        String refreshToken = field(login(Map.of("email", email, "password", PASSWORD)).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Set-Cookie")), "refreshToken");
        assertThat(expiry(refreshToken)).isEqualTo(term.endsAt());
        String rotated = field(requestRefresh(refreshToken).andExpect(status().isOk())
                .andExpect(header().doesNotExist("Set-Cookie")), "refreshToken");
        assertThat(expiry(rotated)).isEqualTo(term.endsAt());

        jdbc.update("UPDATE refresh_token SET created_at=? WHERE token_hash=?", term.startsAt().minusSeconds(1),
                TokenHasher.sha256Hex(rotated));
        requestRefresh(rotated).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_003"));
    }

    @Test
    void 학교_이메일을_현재_학기에_재인증하고_비밀번호도_맞아야_로그인된다() throws Exception {
        jdbc.update("UPDATE member SET student_verified_at=NULL WHERE id=?", memberId);
        login(Map.of("email", email, "password", PASSWORD)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_006"));

        String proof = issueReverificationProof();

        login(Map.of("email", email, "password", "wrong-password", "verificationToken", proof))
                .andExpect(status().isUnauthorized());
        String token = field(login(Map.of("email", email, "password", PASSWORD, "verificationToken", proof))
                .andExpect(status().isOk()), "refreshToken");
        requestRefresh(token).andExpect(status().isOk());
        login(Map.of("email", email, "password", PASSWORD)).andExpect(status().isOk());
    }

    @Test
    void 재인증에_성공하면_재인증_필요_표시가_꺼지고_실패한_시도는_표시를_건드리지_않는다() throws Exception {
        jdbc.update("UPDATE member SET student_verified_at=NULL, student_reverify_required=TRUE WHERE id=?", memberId);
        String proof = issueReverificationProof();

        login(Map.of("email", email, "password", "wrong-password", "verificationToken", proof))
                .andExpect(status().isUnauthorized());
        assertThat(reverifyRequired()).isTrue();

        login(Map.of("email", email, "password", PASSWORD, "verificationToken", proof)).andExpect(status().isOk());
        assertThat(reverifyRequired()).isFalse();
    }

    private String issueReverificationProof() throws Exception {
        AtomicReference<String> code = new AtomicReference<>();
        doAnswer(call -> { code.set(call.getArgument(2)); return null; })
                .when(mail).send(eq(email), eq(VerificationPurpose.STUDENT_REVERIFY), anyString());
        mvc.perform(post("/api/v1/verifications/email").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("email", email, "purpose", "STUDENT_REVERIFY"))))
                .andExpect(status().isOk());
        assertThat(code.get()).isNotBlank();
        return field(mvc.perform(post("/api/v1/verifications/email/confirm").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("email", email, "purpose", "STUDENT_REVERIFY", "code", code.get()))))
                .andExpect(status().isOk()), "verificationToken");
    }

    private boolean reverifyRequired() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT student_reverify_required FROM member WHERE id=?", Boolean.class, memberId));
    }

    private ResultActions login(Map<String, String> request) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(request)));
    }

    private ResultActions requestRefresh(String refreshToken) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("refreshToken", refreshToken))));
    }

    private String field(ResultActions result, String field) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).at("/data/" + field).asText();
    }

    private Instant expiry(String token) {
        return jdbc.queryForObject("SELECT expires_at FROM refresh_token WHERE token_hash=?", java.sql.Timestamp.class,
                TokenHasher.sha256Hex(token)).toInstant();
    }
}
