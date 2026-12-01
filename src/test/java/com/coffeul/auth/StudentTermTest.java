package com.coffeul.auth;

import com.coffeul.auth.api.StudentTerm;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class StudentTermTest {

    @ParameterizedTest
    @CsvSource({
            "2026-02-28T14:59:59.999999Z, 2025-08-31T15:00:00Z, 2026-02-28T15:00:00Z",
            "2026-02-28T15:00:00Z, 2026-02-28T15:00:00Z, 2026-08-31T15:00:00Z",
            "2026-08-31T14:59:59.999999Z, 2026-02-28T15:00:00Z, 2026-08-31T15:00:00Z",
            "2026-08-31T15:00:00Z, 2026-08-31T15:00:00Z, 2027-02-28T15:00:00Z"
    })
    void 학기는_한국_시간_자정에_바뀐다(String time, String from, String to) {
        StudentTerm current = StudentTerm.at(Instant.parse(time));
        assertThat(current.startsAt()).isEqualTo(Instant.parse(from));
        assertThat(current.endsAt()).isEqualTo(Instant.parse(to));
        assertThat(current.contains(current.startsAt())).isTrue();
        assertThat(current.contains(current.endsAt())).isFalse();
    }
}
