package com.coffeul.store.application;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/**
 * 직원 비밀번호 규칙과 임시 비밀번호 생성 (B10).
 * 규칙은 고객과 같다: 8자 이상 72바이트 이하, 영문과 숫자를 모두 포함. 72바이트는 BCrypt가 그 뒤를 잘라버리기 때문이다.
 */
final class StaffPasswordRules {

    private static final int MIN_LENGTH = 8;
    private static final int MAX_BYTES = 72;
    private static final int TEMPORARY_LENGTH = 10;
    // 받아 적다 헷갈리는 글자(0·O·1·l·I)는 뺐다.
    private static final String LETTERS = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String DIGITS = "23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private StaffPasswordRules() {
    }

    static boolean isValid(String password) {
        if (!fitsBcrypt(password) || password.length() < MIN_LENGTH) {
            return false;
        }
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') {
                hasLetter = true;
            } else if (c >= '0' && c <= '9') {
                hasDigit = true;
            }
        }
        return hasLetter && hasDigit;
    }

    static boolean fitsBcrypt(String password) {
        return password != null && password.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
    }

    /** 규칙을 만족하는 무작위 임시 비밀번호. 영문과 숫자가 반드시 하나씩은 들어간다. */
    static String generateTemporary() {
        String all = LETTERS + DIGITS;
        char[] chars = new char[TEMPORARY_LENGTH];
        chars[0] = LETTERS.charAt(RANDOM.nextInt(LETTERS.length()));
        chars[1] = DIGITS.charAt(RANDOM.nextInt(DIGITS.length()));
        for (int i = 2; i < chars.length; i++) {
            chars[i] = all.charAt(RANDOM.nextInt(all.length()));
        }
        for (int i = chars.length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char swap = chars[i];
            chars[i] = chars[j];
            chars[j] = swap;
        }
        return new String(chars);
    }
}
