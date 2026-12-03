package com.coffeul.store.application;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class StaffPasswordRulesTest {

    @Test
    void 여덟_자_이상이고_영문과_숫자가_모두_있어야_한다() {
        assertThat(StaffPasswordRules.isValid("abcd1234")).isTrue();
        assertThat(StaffPasswordRules.isValid("Abcd1234!@")).isTrue();
        assertThat(StaffPasswordRules.isValid("abc1234")).isFalse();
        assertThat(StaffPasswordRules.isValid("abcdefgh")).isFalse();
        assertThat(StaffPasswordRules.isValid("12345678")).isFalse();
        assertThat(StaffPasswordRules.isValid(null)).isFalse();
        assertThat(StaffPasswordRules.isValid("")).isFalse();
    }

    @Test
    void BCrypt가_자르는_72바이트를_넘으면_받지_않는다() {
        assertThat(StaffPasswordRules.isValid("a1" + "x".repeat(70))).isTrue();
        assertThat(StaffPasswordRules.isValid("a1" + "x".repeat(71))).isFalse();
        assertThat(StaffPasswordRules.isValid("a1" + "가".repeat(24))).isFalse();
    }

    @Test
    void 임시_비밀번호는_규칙을_만족하고_헷갈리는_글자가_없고_매번_다르다() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            String password = StaffPasswordRules.generateTemporary();
            assertThat(password).hasSize(10).matches("[a-zA-Z2-9]+").doesNotContainPattern("[0O1lIo]");
            assertThat(StaffPasswordRules.isValid(password)).isTrue();
            seen.add(password);
        }
        assertThat(seen).hasSize(500);
    }
}
