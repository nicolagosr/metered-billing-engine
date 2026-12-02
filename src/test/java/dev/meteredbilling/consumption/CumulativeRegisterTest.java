package dev.meteredbilling.consumption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.consumption.CumulativeRegister.Point;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CumulativeRegisterTest {

    private static Instant t(String iso) {
        return Instant.parse(iso);
    }

    private static Point p(String iso, String value) {
        return new Point(t(iso), new BigDecimal(value));
    }

    private static CumulativeRegister register(Point... points) {
        return new CumulativeRegister(UUID.randomUUID(), List.of(points));
    }

    @Test
    @DisplayName("a boundary between readings is pro-rated linearly")
    void proRatesLinearly() {
        // 24 kWh over the day of 1 Jan: a quarter of the day is 6 kWh.
        CumulativeRegister r = register(p("2026-01-01T00:00:00Z", "100"), p("2026-01-02T00:00:00Z", "124"));

        assertThat(r.between(t("2026-01-01T00:00:00Z"), t("2026-01-01T06:00:00Z"))).isEqualByComparingTo("6");
        assertThat(r.valueAt(t("2026-01-01T06:00:00Z"))).isEqualByComparingTo("106").hasScaleOf(6);
    }

    @Test
    @DisplayName("a boundary on a reading uses that reading exactly")
    void boundaryOnReading() {
        CumulativeRegister r = register(p("2026-01-01T00:00:00Z", "100"), p("2026-01-02T00:00:00Z", "124.125"),
                p("2026-01-03T00:00:00Z", "130"));

        assertThat(r.valueAt(t("2026-01-02T00:00:00Z"))).isEqualByComparingTo("124.125");
        assertThat(r.between(t("2026-01-01T00:00:00Z"), t("2026-01-03T00:00:00Z"))).isEqualByComparingTo("30");
    }

    @Test
    @DisplayName("a gap spreads its usage evenly: 300 kWh over 10 days is 30 kWh a day")
    void gap() {
        CumulativeRegister r = register(p("2026-01-01T00:00:00Z", "0"), p("2026-01-11T00:00:00Z", "300"));

        assertThat(r.between(t("2026-01-05T00:00:00Z"), t("2026-01-06T00:00:00Z"))).isEqualByComparingTo("30");
    }

    @Test
    @DisplayName("before the first reading the register is flat: nothing is attributed before it")
    void beforeFirstReading() {
        CumulativeRegister r = register(p("2026-01-10T00:00:00Z", "500"), p("2026-01-20T00:00:00Z", "600"));

        assertThat(r.between(t("2026-01-01T00:00:00Z"), t("2026-01-10T00:00:00Z"))).isEqualByComparingTo("0");
        assertThat(r.between(t("2026-01-01T00:00:00Z"), t("2026-01-20T00:00:00Z"))).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("after the last reading the register is unknown: incomplete, never extrapolated")
    void afterLastReading() {
        CumulativeRegister r = register(p("2026-01-01T00:00:00Z", "100"), p("2026-01-20T00:00:00Z", "290"));

        assertThatThrownBy(() -> r.between(t("2026-01-01T00:00:00Z"), t("2026-02-01T00:00:00Z")))
                .isInstanceOf(ReadingsIncompleteException.class)
                .hasMessageContaining("last valid reading at 2026-01-20T00:00:00Z");
        assertThat(r.covers(t("2026-01-20T00:00:00Z"))).isTrue();
        assertThat(r.covers(t("2026-01-20T00:00:00.000001Z"))).isFalse();
    }

    @Test
    @DisplayName("a single reading: zero usage up to it, incomplete after it")
    void singleReading() {
        CumulativeRegister r = register(p("2026-01-15T00:00:00Z", "42"));

        assertThat(r.between(t("2026-01-01T00:00:00Z"), t("2026-01-15T00:00:00Z"))).isEqualByComparingTo("0");
        assertThatThrownBy(() -> r.between(t("2026-01-01T00:00:00Z"), t("2026-01-16T00:00:00Z")))
                .isInstanceOf(ReadingsIncompleteException.class);
    }

    @Test
    @DisplayName("no readings at all: incomplete")
    void noReadings() {
        assertThatThrownBy(() -> register().between(t("2026-01-01T00:00:00Z"), t("2026-01-02T00:00:00Z")))
                .isInstanceOf(ReadingsIncompleteException.class)
                .hasMessageContaining("no valid readings at all");
    }

    @Test
    @DisplayName("interpolation rounds HALF_EVEN to the micro-kWh: 1 kWh over 3 equal thirds")
    void thirds() {
        CumulativeRegister r = register(p("2026-01-01T00:00:00Z", "0"), p("2026-01-01T03:00:00Z", "1"));

        BigDecimal first = r.between(t("2026-01-01T00:00:00Z"), t("2026-01-01T01:00:00Z"));
        BigDecimal second = r.between(t("2026-01-01T01:00:00Z"), t("2026-01-01T02:00:00Z"));
        BigDecimal third = r.between(t("2026-01-01T02:00:00Z"), t("2026-01-01T03:00:00Z"));

        assertThat(first).isEqualByComparingTo("0.333333");
        assertThat(second).isEqualByComparingTo("0.333334");
        assertThat(third).isEqualByComparingTo("0.333333");
        assertThat(first.add(second).add(third)).isEqualByComparingTo("1");
    }

    @Test
    @DisplayName("only a non-decreasing, strictly time-ordered series is a register")
    void validation() {
        assertThatThrownBy(() -> register(p("2026-01-02T00:00:00Z", "1"), p("2026-01-01T00:00:00Z", "2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> register(p("2026-01-01T00:00:00Z", "2"), p("2026-01-02T00:00:00Z", "1")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
