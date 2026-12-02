package dev.meteredbilling.billing;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** {@code [start, end)} in local dates of the tariff's time zone. */
public record BillingPeriod(LocalDate start, LocalDate end) {

    public static final int MAX_DAYS = 366;

    public BillingPeriod {
        if (start == null || end == null) {
            throw new IllegalArgumentException("a billing period needs a start and an end");
        }
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("billing period " + start + " – " + end + " is empty");
        }
        if (ChronoUnit.DAYS.between(start, end) > MAX_DAYS) {
            throw new IllegalArgumentException("a billing period is at most " + MAX_DAYS + " days");
        }
    }

    public long days() {
        return ChronoUnit.DAYS.between(start, end);
    }
}
