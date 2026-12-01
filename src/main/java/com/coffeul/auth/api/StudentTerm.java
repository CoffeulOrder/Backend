package com.coffeul.auth.api;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

public record StudentTerm(Instant startsAt, Instant endsAt) {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    public static StudentTerm at(Instant instant) {
        LocalDate date = instant.atZone(KST).toLocalDate();
        LocalDate spring = LocalDate.of(date.getYear(), 3, 1);
        LocalDate fall = LocalDate.of(date.getYear(), 9, 1);
        if (date.isBefore(spring)) {
            return term(fall.minusYears(1), spring);
        }
        if (date.isBefore(fall)) {
            return term(spring, fall);
        }
        return term(fall, spring.plusYears(1));
    }

    public boolean contains(Instant instant) {
        return instant != null && !instant.isBefore(startsAt) && instant.isBefore(endsAt);
    }

    private static StudentTerm term(LocalDate start, LocalDate end) {
        return new StudentTerm(start.atStartOfDay(KST).toInstant(), end.atStartOfDay(KST).toInstant());
    }
}
