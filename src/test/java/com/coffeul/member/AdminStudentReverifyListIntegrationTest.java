package com.coffeul.member;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminStudentReverifyListIntegrationTest extends AbstractIntegrationTest {

    private static final String LIST = "/api/v1/admin/members/student-reverification";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;

    private TestFixtures fixtures;
    private long schoolId;
    private String domain;
    private String admin;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("재인증 목록-" + unique);
        domain = "list-" + unique.substring(0, 8) + ".test.ac.kr";
        admin = bearerForAdmin("ACTIVE");
    }

    @Test
    void 관리자는_학교별로_재인증_필요와_완료_계정을_나눠서_본다() throws Exception {
        long required = member("ACTIVE", false, true);
        long verified = member("ACTIVE", false, false);
        member("WITHDRAWN", false, true);
        member("ACTIVE", true, false);

        list("REQUIRED").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].memberId").value(required))
                .andExpect(jsonPath("$.data.content[0].reverifyRequired").value(true));
        list("VERIFIED").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].memberId").value(verified))
                .andExpect(jsonPath("$.data.content[0].reverifyRequired").value(false));
        list("ALL").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(2));
    }

    @Test
    void 이메일은_앞_두_글자만_남기고_비밀번호_해시는_응답에_없다() throws Exception {
        String email = "ab" + UUID.randomUUID().toString().replace("-", "") + "@" + domain;
        jdbc.update("INSERT INTO `member` (`school_id`, `email`, `password_hash`, `name`, `nickname`, `status`, "
                        + "`student_reverify_required`) VALUES (?, ?, ?, ?, ?, 'ACTIVE', TRUE)",
                schoolId, email, "{bcrypt}비밀해시", "테스트회원", "닉네임");

        list("REQUIRED").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].emailMasked").value("ab***@" + domain))
                .andExpect(jsonPath("$.data.content[0].nickname").value("닉네임"))
                .andExpect(content().string(not(containsString("비밀해시"))))
                .andExpect(content().string(not(containsString(email))));
    }

    @Test
    void 페이지를_나누면_다음_페이지_여부가_맞게_나온다() throws Exception {
        member("ACTIVE", false, true);
        member("ACTIVE", false, true);

        mvc.perform(get(LIST).param("status", "REQUIRED").param("schoolId", String.valueOf(schoolId))
                        .param("page", "0").param("size", "1").header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(true));
        mvc.perform(get(LIST).param("status", "REQUIRED").param("schoolId", String.valueOf(schoolId))
                        .param("page", "1").param("size", "1").header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @Test
    void 관리자가_아니면_목록을_볼_수_없다() throws Exception {
        long merchantId = fixtures.createMerchant(String.format("%010d", UUID.randomUUID().hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        long ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "owner-" + UUID.randomUUID(),
                "test-password", "테스트 사장님", "ACTIVE");
        long memberId = member("ACTIVE", false, true);

        mvc.perform(get(LIST)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("C002"));
        mvc.perform(get(LIST).header("Authorization",
                        bearer(new AuthUser(ownerId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("C003"));
        mvc.perform(get(LIST).header("Authorization",
                        bearer(new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("C003"));
    }

    @Test
    void 비활성_관리자_토큰은_아직_만료_전이어도_거부된다() throws Exception {
        String inactiveAdmin = bearerForAdmin("INACTIVE");

        mvc.perform(get(LIST).header("Authorization", inactiveAdmin))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("C003"));
    }

    @Test
    void 잘못된_조회_조건은_400이다() throws Exception {
        mvc.perform(get(LIST).param("status", "UNKNOWN").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
        mvc.perform(get(LIST).param("size", "51").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
        mvc.perform(get(LIST).param("page", "-1").header("Authorization", admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("C001"));
    }

    private ResultActions list(String status) throws Exception {
        return mvc.perform(get(LIST).param("status", status).param("schoolId", String.valueOf(schoolId))
                .header("Authorization", admin));
    }

    private long member(String memberStatus, boolean appReview, boolean reverifyRequired) {
        String email = "m" + UUID.randomUUID().toString().replace("-", "") + "@" + domain;
        jdbc.update("INSERT INTO `member` (`school_id`, `email`, `password_hash`, `name`, `status`, `app_review`, "
                        + "`student_verified_at`, `student_reverify_required`) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                schoolId, email, "{bcrypt}테스트해시", "테스트회원", memberStatus, appReview, appReview ? Instant.now() : null,
                reverifyRequired);
        return jdbc.queryForObject("SELECT id FROM `member` WHERE email = ?", Long.class, email);
    }

    private String bearerForAdmin(String accountStatus) {
        long adminId = fixtures.createStaffAccount(null, "ADMIN", "admin-" + UUID.randomUUID(),
                "test-password", "테스트 운영자", accountStatus);
        return bearer(new AuthUser(adminId, AuthUser.SubjectType.STAFF, AuthUser.Role.ADMIN, null, null));
    }

    private String bearer(AuthUser user) {
        return "Bearer " + tokens.encode(user, Instant.now());
    }
}
