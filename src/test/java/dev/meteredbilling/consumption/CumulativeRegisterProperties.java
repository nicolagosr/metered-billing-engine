package dev.meteredbilling.consumption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

import dev.meteredbilling.consumption.CumulativeRegister.Point;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

class CumulativeRegisterProperties {

    private static final Instant ORIGIN = Instant.parse("2026-01-01T00:00:00Z");
    /** Ninety days, in seconds. */
    private static final long HORIZON = 90L * 24 * 3600;

    /** 1–40 readings at random instants, with random non-negative increments to the Wh. */
    @Provide
    Arbitrary<CumulativeRegister> registers() {
        Arbitrary<TreeSet<Long>> offsets = Arbitraries.longs().between(0, HORIZON).set().ofMinSize(1).ofMaxSize(40)
                .map(TreeSet::new);
        Arbitrary<List<Long>> increments = Arbitraries.longs().between(0, 5_000_000).list().ofSize(40);
        return Combinators.combine(offsets, increments).as((times, steps) -> {
            List<Point> points = new ArrayList<>();
            long wh = 1_000_000;
            int i = 0;
            for (long offset : times) {
                wh += steps.get(i++);
                points.add(new Point(ORIGIN.plusSeconds(offset), BigDecimal.valueOf(wh, 3)));
            }
            return new CumulativeRegister(UUID.randomUUID(), points);
        });
    }

    /** Instants anywhere from before the first reading to the last, at microsecond resolution. */
    @Provide
    Arbitrary<List<Long>> threeOffsets() {
        return Arbitraries.longs().between(-86_400_000_000L, HORIZON * 1_000_000).list().ofSize(3)
                .map(l -> l.stream().sorted().toList());
    }

    private static Instant clamp(CumulativeRegister register, long micros) {
        Instant t = ORIGIN.plusNanos(micros * 1_000);
        return t.isAfter(register.coveredUntil()) ? register.coveredUntil() : t;
    }

    @Property(tries = 2000)
    void consumptionIsAdditive(@ForAll("registers") CumulativeRegister register, @ForAll("threeOffsets") List<Long> abc) {
        Instant a = clamp(register, abc.get(0));
        Instant b = clamp(register, abc.get(1));
        Instant c = clamp(register, abc.get(2));

        assertThat(register.between(a, c)).isEqualByComparingTo(register.between(a, b).add(register.between(b, c)));
    }

    @Property(tries = 2000)
    void consumptionIsNonNegativeAndBoundedByTheRegister(
            @ForAll("registers") CumulativeRegister register, @ForAll("threeOffsets") List<Long> abc) {
        Instant a = clamp(register, abc.get(0));
        Instant b = clamp(register, abc.get(2));
        BigDecimal total = register.points().getLast().value().subtract(register.points().getFirst().value());

        assertThat(register.between(a, b)).isNotNegative().isLessThanOrEqualTo(total);
    }

    @Property(tries = 1000)
    void theWholeRangeIsExactlyLastMinusFirst(@ForAll("registers") CumulativeRegister register) {
        List<Point> points = register.points();
        assertThat(register.between(points.getFirst().at().minusSeconds(3600), points.getLast().at()))
                .isEqualByComparingTo(points.getLast().value().subtract(points.getFirst().value()));
    }

    /** Interpolation stays within rounding of the exact line between the two readings. */
    @Property(tries = 2000)
    void interpolationIsLinearWithinRounding(
            @ForAll("registers") CumulativeRegister register, @ForAll("threeOffsets") List<Long> abc) {
        Instant t = clamp(register, abc.get(1));
        List<Point> points = register.points();
        if (!t.isAfter(points.getFirst().at())) {
            return;
        }
        int i = 1;
        while (points.get(i).at().isBefore(t)) {
            i++;
        }
        Point left = points.get(i - 1);
        Point right = points.get(i);
        double fraction = (double) Duration.between(left.at(), t).toNanos()
                / Duration.between(left.at(), right.at()).toNanos();
        double exact = left.value().doubleValue() + fraction * right.value().subtract(left.value()).doubleValue();

        // A double is only the oracle here; the tolerance covers its own error and the 1e-6 rounding.
        assertThat(register.valueAt(t).doubleValue()).isCloseTo(exact, offset(1e-5));
    }
}
