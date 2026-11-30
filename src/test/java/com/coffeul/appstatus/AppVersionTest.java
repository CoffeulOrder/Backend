package com.coffeul.appstatus;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AppVersionTest {

    @Test
    void 빠진_자리는_0으로_본다() {
        assertThat(AppVersion.parse("1.2")).contains(new AppVersion(1, 2, 0));
        assertThat(AppVersion.parse("3")).contains(new AppVersion(3, 0, 0));
    }

    @Test
    void 꼬리표는_비교에서_뺀다() {
        assertThat(AppVersion.parse("1.2.3-beta.1")).contains(new AppVersion(1, 2, 3));
        assertThat(AppVersion.parse("1.2.3+45")).contains(new AppVersion(1, 2, 3));
    }

    @Test
    void 숫자로_비교한다_문자열_순서가_아니다() {
        assertThat(AppVersion.parse("1.10.0").orElseThrow())
                .isGreaterThan(AppVersion.parse("1.9.9").orElseThrow());
        assertThat(AppVersion.parse("2.0.0").orElseThrow())
                .isGreaterThan(AppVersion.parse("1.99.99").orElseThrow());
        assertThat(AppVersion.parse("1.2").orElseThrow())
                .isEqualByComparingTo(AppVersion.parse("1.2.0").orElseThrow());
    }

    @Test
    void 형식이_아니면_빈_값이다() {
        assertThat(AppVersion.parse(null)).isEmpty();
        assertThat(AppVersion.parse("")).isEmpty();
        assertThat(AppVersion.parse("v1.2.3")).isEmpty();
        assertThat(AppVersion.parse("1.2.3.4")).isEmpty();
        assertThat(AppVersion.parse("1..2")).isEmpty();
        assertThat(AppVersion.parse("latest")).isEmpty();
    }
}
