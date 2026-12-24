package com.coffeul.verification;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.support.MailTestConfig;
import com.coffeul.support.RecordingMailSender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Flyway 시드(을지대학교 성남캠퍼스 · 학생 g.eulji.ac.kr · 교직원 eulji.ac.kr)가 실제로 들어갔는지.
 * <p>이게 없으면 REQ-EV-001이 모든 학교 이메일을 EV001로 막아서 서버가 회원을 하나도 못 받는다 —
 * 테스트는 각자 도메인을 심어서 통과하므로, 진짜 학교 도메인은 여기서만 확인된다.
 */
@Import(MailTestConfig.class)
class SchoolSeedIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private RecordingMailSender mailSender;

    @Test
    void 을지대_성남캠퍼스와_학교_이메일_도메인이_들어있다() {
        Long schoolId = jdbcTemplate.queryForObject(
                "SELECT `id` FROM `school` WHERE `name` = ? AND `campus` = ?",
                Long.class, "을지대학교", "성남캠퍼스");
        assertThat(schoolId).isNotNull();

        Long linkedSchoolId = jdbcTemplate.queryForObject(
                "SELECT `school_id` FROM `school_email_domain` WHERE `domain` = ?",
                Long.class, "g.eulji.ac.kr");
        assertThat(linkedSchoolId).isEqualTo(schoolId);
    }

    @Test
    void 실제_학교_이메일로_인증코드를_받을_수_있다() throws Exception {
        mailSender.reset();
        String email = "test-" + UUID.randomUUID().toString().substring(0, 8) + "@g.eulji.ac.kr";

        mockMvc.perform(post("/api/v1/verifications/email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "purpose", "SIGNUP"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(email));

        assertThat(mailSender.lastCode).matches("\\d{6}");
    }

    @Test
    void 교직원_메일_도메인도_같은_학교에_연결돼_있다() {
        List<Long> schoolIds = jdbcTemplate.queryForList(
                "SELECT `school_id` FROM `school_email_domain` WHERE `domain` IN (?, ?)",
                Long.class, "g.eulji.ac.kr", "eulji.ac.kr");

        assertThat(schoolIds).hasSize(2);
        assertThat(schoolIds).containsOnly(schoolIds.get(0));
    }

    @Test
    void 교직원_메일로_가입하고_로그인할_수_있다() throws Exception {
        mailSender.reset();
        String email = "staff-" + UUID.randomUUID().toString().substring(0, 8) + "@eulji.ac.kr";

        postJson("/api/v1/verifications/email", Map.of("email", email, "purpose", "SIGNUP"))
                .andExpect(status().isOk());
        MvcResult confirm = postJson("/api/v1/verifications/email/confirm",
                Map.of("email", email, "purpose", "SIGNUP", "code", mailSender.lastCode))
                .andExpect(status().isOk())
                .andReturn();
        String token = objectMapper.readTree(confirm.getResponse().getContentAsString())
                .path("data").path("verificationToken").asText();

        postJson("/api/v1/members", Map.of(
                "verificationToken", token,
                "nickname", "교직원",
                "password", "coffee1234",
                "agreements", List.of(
                        Map.of("type", "SERVICE", "version", "2026-10-01", "agreed", true),
                        Map.of("type", "PRIVACY", "version", "2026-10-01", "agreed", true))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.email").value(email))
                .andExpect(jsonPath("$.data.school.name").value("을지대학교"))
                .andExpect(jsonPath("$.data.school.campus").value("성남캠퍼스"));

        postJson("/api/v1/auth/login", Map.of("email", email, "password", "coffee1234"))
                .andExpect(status().isOk());
    }

    @Test
    void 하위_도메인이나_비슷한_도메인은_여전히_거부된다() throws Exception {
        for (String domain : List.of("sub.eulji.ac.kr", "eulji.ac.kr.example.com", "noteulji.ac.kr")) {
            postJson("/api/v1/verifications/email", Map.of("email", "someone@" + domain, "purpose", "SIGNUP"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("EV001"));
        }
    }

    private ResultActions postJson(String path, Map<String, ?> body) throws Exception {
        return mockMvc.perform(post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }
}
