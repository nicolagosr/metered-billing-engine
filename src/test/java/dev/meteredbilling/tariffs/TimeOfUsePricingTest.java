package dev.meteredbilling.tariffs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.tariffs.TimeOfUsePricing.BandInterval;
import dev.meteredbilling.tariffs.TimeOfUsePricing.TouBand;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class TimeOfUsePricingTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final BigDecimal PRICE = new BigDecimal("0.30");

    private static DailyWindow w(String from, String to) {
        return new DailyWindow(LocalTime.parse(from), LocalTime.parse(to));
    }

    private static TouBand band(String name, DailyWindow... windows) {
        return new TouBand(name, PRICE, List.of(windows));
    }

    /** PEAK 07:00–22:00, OFF_PEAK 22:00–07:00. */
    private static final TimeOfUsePricing DAY_NIGHT = new TimeOfUsePricing(List.of(
            band("PEAK", w("07:00", "22:00")),
            band("OFF_PEAK", w("22:00", "07:00"))));

    private static Instant local(String date, String time) {
        return ZonedDateTime.of(LocalDate.parse(date), LocalTime.parse(time), BERLIN).toInstant();
    }

    private static Map<String, Duration> hoursPerBand(List<BandInterval> intervals) {
        return intervals.stream().collect(Collectors.groupingBy(BandInterval::band,
                Collectors.reducing(Duration.ZERO, i -> Duration.between(i.from(), i.to()), Duration::plus)));
    }

    @Nested
    @DisplayName("the bands must partition the day")
    class Validation {

        @Test
        void rejectsOverlap() {
            assertThatThrownBy(() -> new TimeOfUsePricing(List.of(
                    band("PEAK", w("07:00", "22:00")),
                    band("OFF_PEAK", w("21:00", "07:00")))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("overlap at 21:00");
        }

        @Test
        void rejectsGap() {
            assertThatThrownBy(() -> new TimeOfUsePricing(List.of(
                    band("PEAK", w("07:00", "22:00")),
                    band("OFF_PEAK", w("22:30", "07:00")))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("no band covers 22:00");
        }

        @Test
        void rejectsDuplicateBandsAndSingleBand() {
            assertThatThrownBy(() -> new TimeOfUsePricing(List.of(
                    band("PEAK", w("07:00", "22:00")), band("PEAK", w("22:00", "07:00")))))
                    .hasMessageContaining("duplicate band");
            assertThatThrownBy(() -> new TimeOfUsePricing(List.of(band("ALL", w("00:00", "12:00")))))
                    .hasMessageContaining("at least two bands");
        }

        @Test
        void rejectsAmbiguousAndSubMinuteWindows() {
            assertThatThrownBy(() -> w("07:00", "07:00")).hasMessageContaining("ambiguous");
            assertThatThrownBy(() -> w("07:00:30", "08:00")).hasMessageContaining("minute resolution");
        }

        @Test
        @DisplayName("a band may have several windows, and a window may end at midnight")
        void severalWindows() {
            TimeOfUsePricing threeBands = new TimeOfUsePricing(List.of(
                    band("PEAK", w("08:00", "12:00"), w("17:00", "21:00")),
                    band("SHOULDER", w("12:00", "17:00"), w("21:00", "00:00")),
                    band("NIGHT", w("00:00", "08:00"))));

            Map<String, Duration> hours = hoursPerBand(
                    threeBands.split(local("2026-06-10", "00:00"), local("2026-06-11", "00:00"), BERLIN));
            assertThat(hours).containsEntry("PEAK", Duration.ofHours(8))
                    .containsEntry("SHOULDER", Duration.ofHours(8))
                    .containsEntry("NIGHT", Duration.ofHours(8));
        }
    }

    @Nested
    @DisplayName("windows are local time in the tariff's zone, and follow daylight saving")
    class DaylightSaving {

        @Test
        @DisplayName("an ordinary day: 15 h peak, 9 h off-peak")
        void ordinaryDay() {
            Map<String, Duration> hours = hoursPerBand(
                    DAY_NIGHT.split(local("2026-06-10", "00:00"), local("2026-06-11", "00:00"), BERLIN));

            assertThat(hours).containsEntry("PEAK", Duration.ofHours(15)).containsEntry("OFF_PEAK", Duration.ofHours(9));
        }

        @Test
        @DisplayName("spring forward (29 Mar 2026): the day has 23 h, the night window loses the hour")
        void springForward() {
            List<BandInterval> intervals =
                    DAY_NIGHT.split(local("2026-03-29", "00:00"), local("2026-03-30", "00:00"), BERLIN);

            assertThat(hoursPerBand(intervals))
                    .containsEntry("PEAK", Duration.ofHours(15))
                    .containsEntry("OFF_PEAK", Duration.ofHours(8));
            // 00:00–07:00 on the transition day is six real hours.
            assertThat(Duration.between(intervals.getFirst().from(), intervals.getFirst().to()))
                    .isEqualTo(Duration.ofHours(6));
        }

        @Test
        @DisplayName("fall back (25 Oct 2026): the day has 25 h, the night window gains the hour")
        void fallBack() {
            List<BandInterval> intervals =
                    DAY_NIGHT.split(local("2026-10-25", "00:00"), local("2026-10-26", "00:00"), BERLIN);

            assertThat(hoursPerBand(intervals))
                    .containsEntry("PEAK", Duration.ofHours(15))
                    .containsEntry("OFF_PEAK", Duration.ofHours(10));
            assertThat(Duration.between(intervals.getFirst().from(), intervals.getFirst().to()))
                    .isEqualTo(Duration.ofHours(8));
        }

        @Test
        @DisplayName("a boundary inside the spring-forward gap still joins its neighbours exactly")
        void boundaryInsideTheGap() {
            TimeOfUsePricing gapBoundary = new TimeOfUsePricing(List.of(
                    band("EARLY", w("00:00", "02:30")),
                    band("REST", w("02:30", "00:00"))));

            List<BandInterval> intervals =
                    gapBoundary.split(local("2026-03-29", "00:00"), local("2026-03-30", "00:00"), BERLIN);

            assertThat(intervals).hasSize(2);
            assertThat(intervals.get(0).to()).isEqualTo(intervals.get(1).from());
            // 02:30 does not exist that night; it resolves to the jump itself, 02:00 CET = 01:00 UTC.
            assertThat(intervals.get(0).to()).isEqualTo(Instant.parse("2026-03-29T01:00:00Z"));
            assertThat(hoursPerBand(intervals).values().stream().reduce(Duration.ZERO, Duration::plus))
                    .isEqualTo(Duration.ofHours(23));
        }

        @Test
        @DisplayName("regression: a window boundary inside the gap does not overlap a later boundary")
        void gapBoundariesStayOrdered() {
            // Found by TimeOfUseProperties on 8 Mar 2026 in New York: with ZonedDateTime.of,
            // 02:01 (in the gap) became 03:01 EDT, after the 03:00 boundary of the next window.
            ZoneId newYork = ZoneId.of("America/New_York");
            TimeOfUsePricing schedule = new TimeOfUsePricing(List.of(
                    band("A", w("00:00", "02:01")),
                    band("B", w("02:01", "03:00")),
                    band("A2", w("03:00", "00:00"))));
            Instant from = ZonedDateTime.of(LocalDate.parse("2026-03-08"), LocalTime.MIDNIGHT, newYork).toInstant();

            List<BandInterval> intervals = schedule.split(from, from.plus(Duration.ofHours(23)), newYork);

            assertThat(intervals).extracting(BandInterval::band).containsExactly("A", "A2");
            assertThat(intervals.get(0).to()).isEqualTo(intervals.get(1).from()).isEqualTo(Instant.parse("2026-03-08T07:00:00Z"));
        }

        @Test
        @DisplayName("Santiago, 6 Sep 2026: local midnight does not exist, the day starts at 01:00 and has 23 h")
        void midnightInsideTheGap() {
            // Chile springs forward at 24:00: 00:00–01:00 on 6 September never happens, so the
            // local day, and the 22:00–07:00 window with it, starts at the jump (04:00 UTC).
            ZoneId santiago = ZoneId.of("America/Santiago");
            Instant from = Instant.parse("2026-09-06T04:00:00Z");
            Instant to = Instant.parse("2026-09-07T03:00:00Z");

            List<BandInterval> intervals = DAY_NIGHT.split(from, to, santiago);

            assertThat(hoursPerBand(intervals))
                    .containsEntry("PEAK", Duration.ofHours(15))
                    .containsEntry("OFF_PEAK", Duration.ofHours(8));
            // 00:00–07:00 is six real hours: 01:00–07:00.
            assertThat(intervals.getFirst().from()).isEqualTo(from);
            assertThat(Duration.between(intervals.getFirst().from(), intervals.getFirst().to()))
                    .isEqualTo(Duration.ofHours(6));
        }

        @Test
        @DisplayName("Santiago, 6 Sep 2026: a window that lies inside the skipped hour is empty that day")
        void windowInsideTheMidnightGap() {
            ZoneId santiago = ZoneId.of("America/Santiago");
            TimeOfUsePricing schedule = new TimeOfUsePricing(List.of(
                    band("EARLY", w("00:00", "00:30")),
                    band("REST", w("00:30", "00:00"))));
            Instant from = Instant.parse("2026-09-06T04:00:00Z");
            Instant to = Instant.parse("2026-09-07T03:00:00Z");

            List<BandInterval> intervals = schedule.split(from, to, santiago);

            assertThat(intervals).extracting(BandInterval::band).containsExactly("REST");
            assertThat(intervals.getFirst().from()).isEqualTo(from);
            assertThat(intervals.getFirst().to()).isEqualTo(to);
        }

        @Test
        @DisplayName("Santiago, 4 Apr 2026: 23:00–24:00 happens twice, the day has 25 h")
        void santiagoFallBack() {
            ZoneId santiago = ZoneId.of("America/Santiago");
            Instant from = Instant.parse("2026-04-04T03:00:00Z");
            Instant to = Instant.parse("2026-04-05T04:00:00Z");

            Map<String, Duration> hours = hoursPerBand(DAY_NIGHT.split(from, to, santiago));

            assertThat(hours).containsEntry("PEAK", Duration.ofHours(15)).containsEntry("OFF_PEAK", Duration.ofHours(10));
        }

        @Test
        @DisplayName("the same tariff in UTC has no transition: 24 h every day")
        void utcHasNoTransition() {
            Instant from = Instant.parse("2026-03-29T00:00:00Z");
            Map<String, Duration> hours = hoursPerBand(DAY_NIGHT.split(from, from.plus(Duration.ofDays(1)), ZoneId.of("UTC")));

            assertThat(hours).containsEntry("PEAK", Duration.ofHours(15)).containsEntry("OFF_PEAK", Duration.ofHours(9));
        }
    }

    @Test
    @DisplayName("a partial interval is clipped to its own bounds")
    void clipped() {
        List<BandInterval> intervals = DAY_NIGHT.split(local("2026-06-10", "12:00"), local("2026-06-10", "23:00"), BERLIN);

        assertThat(intervals).extracting(BandInterval::band).containsExactly("PEAK", "OFF_PEAK");
        assertThat(hoursPerBand(intervals))
                .containsEntry("PEAK", Duration.ofHours(10))
                .containsEntry("OFF_PEAK", Duration.ofHours(1));
    }
}
