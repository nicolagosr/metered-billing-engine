package dev.meteredbilling.consumption;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The register of one meter as a function of time, R(t), built from its valid readings and
 * linear between consecutive ones. Consumption over {@code [from, to)} is {@code R(to) - R(from)}.
 *
 * <p>Pro-rating the <em>register</em> rather than the interval is what makes consumption
 * additive by construction: {@code use(a, c) = use(a, b) + use(b, c)} for every {@code b},
 * exactly, because the R(b) terms cancel whatever rounding produced them. Splitting a period
 * by tariff version or by time-of-use band can therefore never create or lose a Wh.
 *
 * <p>Edge cases (ADR 002):
 * <ul>
 *   <li><b>Before the first reading</b> R is flat at the first value: the meter had not been
 *       read, so nothing before its first reading is attributed to it.</li>
 *   <li><b>After the last reading</b> R is unknown and {@link ReadingsIncompleteException} is
 *       thrown. A period is billable only once a reading at or after its end has arrived;
 *       usage is never extrapolated.</li>
 *   <li><b>A gap</b> between readings spreads its usage evenly over the gap.</li>
 *   <li><b>A single reading</b> gives zero usage before it and is incomplete after it.</li>
 * </ul>
 */
public final class CumulativeRegister {

    /** Interpolated register values are kept to the micro-kWh, rounded HALF_EVEN. */
    public static final int SCALE = 6;

    public record Point(Instant at, BigDecimal value) {
    }

    private final UUID meterId;
    private final List<Point> points;

    public CumulativeRegister(UUID meterId, List<Point> points) {
        this.meterId = meterId;
        this.points = List.copyOf(points);
        for (int i = 1; i < this.points.size(); i++) {
            Point previous = this.points.get(i - 1);
            Point current = this.points.get(i);
            if (!current.at().isAfter(previous.at())) {
                throw new IllegalArgumentException("register points must be strictly increasing in time");
            }
            if (current.value().compareTo(previous.value()) < 0) {
                throw new IllegalArgumentException("register values must not decrease: " + previous + " -> " + current);
            }
        }
    }

    public UUID meterId() {
        return meterId;
    }

    public List<Point> points() {
        return points;
    }

    /** The last instant R is known at, or null if there are no readings. */
    public Instant coveredUntil() {
        return points.isEmpty() ? null : points.getLast().at();
    }

    public boolean covers(Instant t) {
        return !points.isEmpty() && !t.isAfter(points.getLast().at());
    }

    /** R(t), at {@value #SCALE} decimals. */
    public BigDecimal valueAt(Instant t) {
        if (!covers(t)) {
            throw new ReadingsIncompleteException(meterId, t, coveredUntil());
        }
        Point first = points.getFirst();
        if (!t.isAfter(first.at())) {
            return first.value().setScale(SCALE, RoundingMode.UNNECESSARY);
        }
        int index = upperIndex(t);
        Point right = points.get(index);
        if (right.at().equals(t)) {
            return right.value().setScale(SCALE, RoundingMode.UNNECESSARY);
        }
        Point left = points.get(index - 1);
        BigDecimal elapsed = BigDecimal.valueOf(Duration.between(left.at(), t).toNanos());
        BigDecimal span = BigDecimal.valueOf(Duration.between(left.at(), right.at()).toNanos());
        BigDecimal increase = right.value().subtract(left.value());
        return left.value().add(increase.multiply(elapsed).divide(span, SCALE, RoundingMode.HALF_EVEN));
    }

    /** Consumption over {@code [from, to)}: {@code R(to) - R(from)}, never negative. */
    public BigDecimal between(Instant from, Instant to) {
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("to is before from");
        }
        return valueAt(to).subtract(valueAt(from));
    }

    /** Index of the first point at or after {@code t}; {@code t} is inside the covered range. */
    private int upperIndex(Instant t) {
        int low = 0;
        int high = points.size() - 1;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (points.get(mid).at().isBefore(t)) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }
}
