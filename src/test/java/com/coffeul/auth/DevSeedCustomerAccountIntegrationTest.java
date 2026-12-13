package com.coffeul.auth;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.StudentTerm;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 로컬 개발용 시드(docker/dev-seed/dev-seed.sql)로 만든 고객 계정이 로그인 학기 검사를 통과하는지 본다.
 * 시드 안의 고정 값(사업자번호·로그인 아이디)이 공유 테스트 DB와 부딪치지 않도록, 같은 MySQL 안에 임시 스키마를 따로 만들어
 * Flyway와 시드를 적용하고 지운다.
 */
class DevSeedCustomerAccountIntegrationTest extends AbstractIntegrationTest {

    private static final String SEED_DB = "coffeul_dev_seed_check";
    private static final String SEED_MEMBER_EMAIL = "dev-member@g.eulji.ac.kr";

    private String jdbcUrl(String database) {
        return "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getFirstMappedPort() + "/" + database
                + "?serverTimezone=UTC&characterEncoding=UTF-8&allowPublicKeyRetrieval=true&useSSL=false";
    }

    private Connection rootConnection(String database) throws SQLException {
        return DriverManager.getConnection(jdbcUrl(database), "root", MYSQL.getPassword());
    }

    @BeforeEach
    void createSchema() throws SQLException {
        try (Connection root = rootConnection(""); Statement statement = root.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SEED_DB);
            statement.execute("CREATE DATABASE " + SEED_DB + " CHARACTER SET utf8mb4");
        }
    }

    @AfterEach
    void dropSchema() throws SQLException {
        try (Connection root = rootConnection(""); Statement statement = root.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SEED_DB);
        }
    }

    @Test
    void 시드로_만든_고객_계정은_현재_학기에_인증된_상태라_로그인_학기_검사를_통과한다() throws SQLException {
        Flyway.configure().dataSource(jdbcUrl(SEED_DB), "root", MYSQL.getPassword())
                .locations("classpath:db/migration").load().migrate();

        try (Connection connection = rootConnection(SEED_DB)) {
            // 시드는 `SET @변수`를 쓰므로 한 연결에서 끝까지 실행한다.
            ScriptUtils.executeSqlScript(connection, new FileSystemResource("docker/dev-seed/dev-seed.sql"));

            try (Statement statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT student_verified_at, student_reverify_required FROM member"
                         + " WHERE email = '" + SEED_MEMBER_EMAIL + "'")) {
                assertThat(rows.next()).as("시드가 고객 계정을 만든다").isTrue();
                var verifiedAt = rows.getTimestamp("student_verified_at");
                assertThat(verifiedAt).as("시드 고객 계정의 학생 인증 시각").isNotNull();
                // 로그인 판정과 같은 기준: 인증 시각이 현재 학기 시작 이후여야 AUTH_006으로 막히지 않는다.
                Instant termStart = StudentTerm.at(Instant.now()).startsAt();
                assertThat(verifiedAt.toInstant()).isAfterOrEqualTo(termStart);
                assertThat(rows.getBoolean("student_reverify_required")).isFalse();
            }
        }
    }
}
