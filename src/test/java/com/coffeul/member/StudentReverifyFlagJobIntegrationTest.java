package com.coffeul.member;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.member.application.StudentReverifyFlagJob;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StudentReverifyFlagJobIntegrationTest extends AbstractIntegrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private StudentReverifyFlagJob job;

    private long schoolId;

    @BeforeEach
    void setUp() {
        schoolId = new TestFixtures(jdbc).createSchool("재인증 표시-" + UUID.randomUUID());
    }

    @Test
    void 봄_학기_경계에_현재_학기_인증이_없는_활성_계정만_표시된다() {
        long oneSecondBeforeTerm = member("ACTIVE", at("2027-02-28T23:59:59+09:00"), false, false);
        long neverVerified = member("ACTIVE", null, false, false);
        long exactlyAtTermStart = member("ACTIVE", at("2027-03-01T00:00:00+09:00"), false, false);
        long withdrawn = member("WITHDRAWN", null, false, false);
        long appReview = member("ACTIVE", at("2026-10-01T09:00:00+09:00"), true, false);

        job.reconcile(at("2027-03-01T00:05:00+09:00"));

        assertThat(required(oneSecondBeforeTerm)).isTrue();
        assertThat(required(neverVerified)).isTrue();
        assertThat(required(exactlyAtTermStart)).isFalse();
        assertThat(required(withdrawn)).isFalse();
        assertThat(required(appReview)).isFalse();
    }

    @Test
    void 가을_학기_경계에도_같은_규칙이_적용된다() {
        long oneSecondBeforeTerm = member("ACTIVE", at("2027-08-31T23:59:59+09:00"), false, false);
        long verifiedInSpringTerm = member("ACTIVE", at("2027-03-05T10:00:00+09:00"), false, false);
        long exactlyAtTermStart = member("ACTIVE", at("2027-09-01T00:00:00+09:00"), false, false);

        job.reconcile(at("2027-09-01T00:05:00+09:00"));

        assertThat(required(oneSecondBeforeTerm)).isTrue();
        assertThat(required(verifiedInSpringTerm)).isTrue();
        assertThat(required(exactlyAtTermStart)).isFalse();
    }

    @Test
    void 이번_학기에_이미_인증했는데_남아_있는_표시는_꺼진다() {
        long verifiedThisTerm = member("ACTIVE", at("2027-03-01T01:00:00+09:00"), false, true);

        job.reconcile(at("2027-03-01T00:05:00+09:00").plusSeconds(3600));

        assertThat(required(verifiedThisTerm)).isFalse();
    }

    @Test
    void 같은_시각에_다시_돌려도_결과가_같다() {
        long unverified = member("ACTIVE", null, false, false);
        long verified = member("ACTIVE", at("2027-03-02T09:00:00+09:00"), false, false);
        Instant now = at("2027-03-03T00:05:00+09:00");

        job.reconcile(now);
        job.reconcile(now);

        assertThat(required(unverified)).isTrue();
        assertThat(required(verified)).isFalse();
    }

    private long member(String status, Instant verifiedAt, boolean appReview, boolean flagged) {
        String email = "reverify-" + UUID.randomUUID() + "@test.ac.kr";
        jdbc.update("INSERT INTO `member` (`school_id`, `email`, `password_hash`, `name`, `status`, " +
                        "`student_verified_at`, `app_review`, `student_reverify_required`) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                schoolId, email, "{bcrypt}테스트해시", "테스트회원", status, verifiedAt, appReview, flagged);
        return jdbc.queryForObject("SELECT id FROM `member` WHERE email = ?", Long.class, email);
    }

    private boolean required(long memberId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT student_reverify_required FROM `member` WHERE id = ?", Boolean.class, memberId));
    }

    private static Instant at(String offsetDateTime) {
        return OffsetDateTime.parse(offsetDateTime).toInstant();
    }
}
