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

    /**
     * Zones with 1 h transitions, a 30 min one (Lord Howe), southern-hemisphere DST, one whose
     * spring-forward gap swallows local midnight (Santiago skips 00:00–01:00), and none.
     */
    @Provide
    Arbitrary<ZoneId> zones() {
        return Arbitraries.of("Europe/Berlin", "America/New_York", "Australia/Lord_Howe",
                "Australia/Sydney", "America/Santiago", "Asia/Kolkata", "UTC").map(ZoneId::of);
    }

    /**
     * A random partition of the day into 2–6 windows, dealt round-robin to 2–3 bands. Half the
     * window boundaries fall around the hours that clock changes skip or repeat, where two close
     * boundaries can trip a careless mapping: 01:30–03:30 for most zones, and 23:00–01:10 for
     * Santiago, which changes its clocks at local midnight.
     */
    @Provide
    Arbitrary<TimeOfUsePricing> schedules() {
        Arbitrary<Integer> cutMinute = Arbitraries.oneOf(
                Arbitraries.integers().between(0, 1439), Arbitraries.integers().between(90, 210),
                Arbitraries.integers().between(0, 70), Arbitraries.integers().between(1380, 1439));
        Arbitrary<Set<Integer>> cuts = cutMinute.set().ofMinSize(2).ofMaxSize(6);
        Arbitrary<Integer> bandCount = Arbitraries.integers().between(2, 3);
        return Combinators.combine(cuts, bandCount).as((cutSet, bands) -> {
            TreeSet<Integer> cutMinutes = new TreeSet<>(cutSet);
            int n = Math.max(bands, 2);
            for (int minute = 0; cutMinutes.size() < n; minute++) {
                cutMinutes.add(minute);
            }
            List<Integer> sorted = new ArrayList<>(cutMinutes);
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

    /** Days on which one of the zones above changes its clocks in 2026. */
    private static final List<Instant> TRANSITIONS = List.of(
            "2026-03-08", "2026-03-29", "2026-04-05", "2026-09-06", "2026-10-04", "2026-10-25", "2026-11-01").stream()
            .map(d -> Instant.parse(d + "T00:00:00Z")).toList();

    /**
     * Half anywhere in 2026–2027 at minute resolution, half within two days of a transition,
     * where the bugs are.
     */
    @Provide
    Arbitrary<Instant> instants() {
        Arbitrary<Instant> anywhere = Arbitraries.longs().between(29_446_560L, 30_498_000L)
                .map(m -> Instant.ofEpochSecond(m * 60));
        Arbitrary<Instant> nearTransition = Combinators.combine(
                        Arbitraries.of(TRANSITIONS), Arbitraries.longs().between(-2 * 1440, 2 * 1440))
                .as((day, minutes) -> day.plusSeconds(minutes * 60));
        return Arbitraries.oneOf(anywhere, nearTransition);
    }

    @Property(tries = 1000)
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
