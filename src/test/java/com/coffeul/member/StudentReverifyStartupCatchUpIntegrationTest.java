package com.coffeul.member;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StudentReverifyStartupCatchUpIntegrationTest extends AbstractIntegrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ConfigurableApplicationContext context;

    private long schoolId;

    @BeforeEach
    void setUp() {
        schoolId = new TestFixtures(jdbc).createSchool("재인증 기동 보정-" + UUID.randomUUID());
    }

    @Test
    void 서버가_뜨면_현재_학기_인증이_없는_계정에_표시가_바로_켜진다() {
        long neverVerified = member(null);
        long verifiedLongAgo = member(Instant.parse("2020-01-01T00:00:00Z"));
        long verifiedThisTerm = member(Instant.now());

        context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], context, Duration.ZERO));

        assertThat(required(neverVerified)).isTrue();
        assertThat(required(verifiedLongAgo)).isTrue();
        assertThat(required(verifiedThisTerm)).isFalse();
    }

    private long member(Instant verifiedAt) {
        String email = "startup-" + UUID.randomUUID() + "@test.ac.kr";
        jdbc.update("INSERT INTO `member` (`school_id`, `email`, `password_hash`, `name`, `status`, "
                        + "`student_verified_at`) VALUES (?, ?, ?, ?, 'ACTIVE', ?)",
                schoolId, email, "{bcrypt}테스트해시", "테스트회원", verifiedAt);
        return jdbc.queryForObject("SELECT id FROM `member` WHERE email = ?", Long.class, email);
    }

    private boolean required(long memberId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT student_reverify_required FROM `member` WHERE id = ?", Boolean.class, memberId));
    }
}
