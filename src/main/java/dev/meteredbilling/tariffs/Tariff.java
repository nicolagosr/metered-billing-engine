package dev.meteredbilling.tariffs;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

/** A price plan: a currency, a time zone for its calendar, and its versions in effective order. */
public record Tariff(UUID id, String code, String name, Currency currency, ZoneId timeZone,
                     List<TariffVersion> versions, OffsetDateTime createdAt) {

    /** The part of a billing period priced by one version: {@code [from, to)} in local dates. */
    public record Segment(TariffVersion version, LocalDate from, LocalDate to) {
    }

    public Tariff {
        versions = versions.stream().sorted(Comparator.comparing(TariffVersion::effectiveFrom)).toList();
    }

    /**
     * Splits the local-date period {@code [from, to)} at every version change inside it.
     *
     * @throws NoTariffInEffectException if the period starts before the first version
     */
    public List<Segment> segments(LocalDate from, LocalDate to) {
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("empty period " + from + " – " + to);
        }
        if (versions.isEmpty() || from.isBefore(versions.getFirst().effectiveFrom())) {
            throw new NoTariffInEffectException(code, from);
        }
        List<Segment> segments = new ArrayList<>();
        for (int i = 0; i < versions.size(); i++) {
            LocalDate versionStart = versions.get(i).effectiveFrom();
            LocalDate versionEnd = i + 1 < versions.size() ? versions.get(i + 1).effectiveFrom() : LocalDate.MAX;
            LocalDate start = from.isAfter(versionStart) ? from : versionStart;
            LocalDate end = to.isBefore(versionEnd) ? to : versionEnd;
            if (start.isBefore(end)) {
                segments.add(new Segment(versions.get(i), start, end));
            }
        }
        return segments;
    }
}
