package dev.meteredbilling.tariffs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.meteredbilling.tariffs.TimeOfUsePricing.BandInterval;
import dev.meteredbilling.tariffs.TimeOfUsePricing.TouBand;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

class TimeOfUseProperties {

    /** Zones with 1 h transitions, a 30 min one (Lord Howe), southern-hemisphere DST, and none. */
    @Provide
    Arbitrary<ZoneId> zones() {
        return Arbitraries.of("Europe/Berlin", "America/New_York", "Australia/Lord_Howe",
                "Australia/Sydney", "Asia/Kolkata", "UTC").map(ZoneId::of);
    }

    /** A random partition of the day into 2–6 windows, dealt round-robin to 2–3 bands. */
    @Provide
    Arbitrary<TimeOfUsePricing> schedules() {
        Arbitrary<Set<Integer>> cuts = Arbitraries.integers().between(0, 1439).set().ofMinSize(2).ofMaxSize(6);
        Arbitrary<Integer> bandCount = Arbitraries.integers().between(2, 3);
        return Combinators.combine(cuts, bandCount).as((cutSet, bands) -> {
            List<Integer> sorted = new ArrayList<>(new TreeSet<>(cutSet));
            int n = Math.max(bands, 2);
            while (sorted.size() < n) {
                sorted.add((sorted.getLast() + 1) % 1440);
                sorted = new ArrayList<>(new TreeSet<>(sorted));
            }
            List<List<DailyWindow>> windows = new ArrayList<>();
            for (int b = 0; b < n; b++) {
                windows.add(new ArrayList<>());
            }
            for (int i = 0; i < sorted.size(); i++) {
                int from = sorted.get(i);
                int to = sorted.get((i + 1) % sorted.size());
                windows.get(i % n).add(new DailyWindow(minute(from), minute(to)));
            }
            List<TouBand> result = new ArrayList<>();
            for (int b = 0; b < n; b++) {
                result.add(new TouBand("B" + b, BigDecimal.ONE, windows.get(b)));
            }
            return new TimeOfUsePricing(result);
        });
    }

    private static LocalTime minute(int minuteOfDay) {
        return LocalTime.ofSecondOfDay(minuteOfDay * 60L);
    }

    @Provide
    Arbitrary<Instant> instants() {
        // 2026–2027, at minute resolution, so both DST transitions of each zone are reachable.
        return Arbitraries.longs().between(29_446_560L, 30_498_000L).map(m -> Instant.ofEpochSecond(m * 60));
    }

    @Property(tries = 500)
    void intervalsPartitionTheRangeExactly(
            @ForAll("schedules") TimeOfUsePricing schedule,
            @ForAll("zones") ZoneId zone,
            @ForAll("instants") Instant from,
            @ForAll("lengthsInMinutes") long minutes) {
        Instant to = from.plus(Duration.ofMinutes(minutes));

        List<BandInterval> intervals = schedule.split(from, to, zone);

        assertThat(intervals).isNotEmpty();
        assertThat(intervals.getFirst().from()).isEqualTo(from);
        assertThat(intervals.getLast().to()).isEqualTo(to);
        for (int i = 1; i < intervals.size(); i++) {
            assertThat(intervals.get(i).from()).isEqualTo(intervals.get(i - 1).to());
        }
        assertThat(intervals).allSatisfy(i -> assertThat(i.from()).isBefore(i.to()));
    }

    @Provide
    Arbitrary<Long> lengthsInMinutes() {
        return Arbitraries.longs().between(1, 45L * 24 * 60);
    }
}
