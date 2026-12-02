package dev.meteredbilling.consumption;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Usage of one meter over {@code [from, to)}, with the register values at both ends.
 * {@code startsAtFirstReading} is true when the meter's first ever reading falls inside the
 * range, so the usage before it is zero by definition rather than measured.
 */
public record Consumption(UUID meterId, Instant from, Instant to, BigDecimal registerAtFrom,
                          BigDecimal registerAtTo, BigDecimal quantity, String unit, boolean startsAtFirstReading) {
}
