package com.coffeul.appstatus;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 점으로 나뉜 숫자 버전(1 · 1.2 · 1.2.3). 뒤에 붙는 꼬리표(-beta, +45)는 비교에서 뺀다.
 * 빠진 자리는 0으로 본다 — 1.2와 1.2.0은 같다.
 */
record AppVersion(int major, int minor, int patch) implements Comparable<AppVersion> {

    private static final Pattern FORMAT = Pattern.compile("^(\\d{1,5})(?:\\.(\\d{1,5}))?(?:\\.(\\d{1,5}))?(?:[-+].*)?$");

    /** 형식이 아니면 빈 값. 호출하는 쪽이 400으로 바꿀지 설정 오류로 볼지 정한다. */
    static Optional<AppVersion> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        Matcher matcher = FORMAT.matcher(raw.trim());
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return Optional.of(new AppVersion(part(matcher.group(1)), part(matcher.group(2)), part(matcher.group(3))));
    }

    private static int part(String digits) {
        return digits == null ? 0 : Integer.parseInt(digits);
    }

    @Override
    public int compareTo(AppVersion other) {
        if (major != other.major) {
            return Integer.compare(major, other.major);
        }
        if (minor != other.minor) {
            return Integer.compare(minor, other.minor);
        }
        return Integer.compare(patch, other.patch);
    }
}
