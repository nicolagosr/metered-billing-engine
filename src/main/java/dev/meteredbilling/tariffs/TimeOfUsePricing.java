package dev.meteredbilling.tariffs;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Time-of-use pricing: bands (PEAK, OFF_PEAK, …) each with a unit price and the daily windows
 * of local time in which it applies. The windows of all bands must partition the day: every
 * minute belongs to exactly one band, which the constructor checks.
 *
 * <p>Windows are local wall-clock times in the tariff's time zone, so they follow daylight
 * saving: on the day clocks go forward a {@code 00:00–07:00} window lasts six hours, on the
 * day they go back eight. See {@link #split(Instant, Instant, ZoneId)}.
 */
public record TimeOfUsePricing(List<TouBand> bands) implements EnergyPricing {

    public record TouBand(String name, BigDecimal unitPrice, List<DailyWindow> windows) {
        public TouBand {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("a band needs a name");
            }
            Prices.requireUnitPrice(unitPrice, "unit price of band " + name);
            if (windows == null || windows.isEmpty()) {
                throw new IllegalArgumentException("band " + name + " needs at least one window");
            }
            windows = List.copyOf(windows);
        }
    }

    /** {@code [from, to)} of real time during which {@code band} applies. */
    public record BandInterval(String band, Instant from, Instant to) {
    }

    public TimeOfUsePricing {
        if (bands == null || bands.size() < 2) {
            throw new IllegalArgumentException("time-of-use pricing needs at least two bands");
        }
        bands = List.copyOf(bands);
        Set<String> names = new HashSet<>();
        String[] owner = new String[1440];
        for (TouBand band : bands) {
            if (!names.add(band.name())) {
                throw new IllegalArgumentException("duplicate band " + band.name());
            }
            for (DailyWindow window : band.windows()) {
                for (int minute : window.minutesOfDay()) {
                    if (owner[minute] != null) {
                        throw new IllegalArgumentException("bands " + owner[minute] + " and " + band.name()
                                + " overlap at " + LocalTime.ofSecondOfDay(minute * 60L));
                    }
                    owner[minute] = band.name();
                }
            }
        }
        for (int minute = 0; minute < 1440; minute++) {
            if (owner[minute] == null) {
                throw new IllegalArgumentException("no band covers " + LocalTime.ofSecondOfDay(minute * 60L));
            }
        }
    }

    @Override
    public String model() {
        return "TIME_OF_USE";
    }

    public TouBand band(String name) {
        return bands.stream().filter(b -> b.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no band " + name));
    }

    /**
     * Cuts {@code [from, to)} into the intervals of real time each band covers, in order.
     *
     * <p>Each local boundary is mapped to an instant with {@link ZonedDateTime#of}: a time that
     * falls in a spring-forward gap moves forward by the length of the gap, and a time in an
     * autumn overlap takes the earlier offset. Because every window boundary is mapped the same
     * way, consecutive windows still meet exactly, and the intervals partition {@code [from, to)}
     * with no gap and no overlap whatever the zone's transitions.
     */
    public List<BandInterval> split(Instant from, Instant to, ZoneId zone) {
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("empty interval: " + from + " – " + to);
        }
        List<BandInterval> intervals = new ArrayList<>();
        // Start a day early: a window past midnight that began the evening before covers `from`.
        LocalDate day = from.atZone(zone).toLocalDate().minusDays(1);
        LocalDate lastDay = to.atZone(zone).toLocalDate();
        for (; !day.isAfter(lastDay); day = day.plusDays(1)) {
            for (TouBand band : bands) {
                for (DailyWindow window : band.windows()) {
                    Instant start = ZonedDateTime.of(day, window.from(), zone).toInstant();
                    LocalDate endDay = window.wrapsMidnight() ? day.plusDays(1) : day;
                    Instant end = ZonedDateTime.of(endDay, window.to(), zone).toInstant();
                    Instant clippedStart = start.isAfter(from) ? start : from;
                    Instant clippedEnd = end.isBefore(to) ? end : to;
                    if (clippedStart.isBefore(clippedEnd)) {
                        intervals.add(new BandInterval(band.name(), clippedStart, clippedEnd));
                    }
                }
            }
        }
        intervals.sort(Comparator.comparing(BandInterval::from));
        return intervals;
    }
}
