package com.coffeul.member.presentation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AdminStudentReverifyControllerMaskEmailTest {

    @Test
    void 아이디가_세_글자_이상이면_앞_두_글자만_남긴다() {
        assertThat(AdminStudentReverifyController.maskEmail("abc@eulji.ac.kr")).isEqualTo("ab***@eulji.ac.kr");
        assertThat(AdminStudentReverifyController.maskEmail("minseop2024@eulji.ac.kr")).isEqualTo("mi***@eulji.ac.kr");
    }

    @Test
    void 아이디가_두_글자_이하면_첫_글자만_남긴다() {
        assertThat(AdminStudentReverifyController.maskEmail("ab@eulji.ac.kr")).isEqualTo("a***@eulji.ac.kr");
        assertThat(AdminStudentReverifyController.maskEmail("a@eulji.ac.kr")).isEqualTo("a***@eulji.ac.kr");
    }

    @Test
    void 형식이_이상하거나_없으면_아이디를_드러내지_않는다() {
        assertThat(AdminStudentReverifyController.maskEmail(null)).isNull();
        assertThat(AdminStudentReverifyController.maskEmail("@eulji.ac.kr")).isEqualTo("***");
        assertThat(AdminStudentReverifyController.maskEmail("no-at-sign")).isEqualTo("***");
    }
}
