package dev.meteredbilling.billing;

import dev.meteredbilling.consumption.CumulativeRegister;
import dev.meteredbilling.shared.money.Money;
import dev.meteredbilling.tariffs.Tariff;
import dev.meteredbilling.tariffs.Tariff.Segment;
import dev.meteredbilling.tariffs.TieredPricing;
import dev.meteredbilling.tariffs.TieredPricing.TierQuantity;
import dev.meteredbilling.tariffs.TimeOfUsePricing;
import dev.meteredbilling.tariffs.TimeOfUsePricing.BandInterval;
import dev.meteredbilling.tariffs.TimeOfUsePricing.TouBand;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Prices a billing period. Pure: tariff and registers in, lines out.
 *
 * <ol>
 *   <li>The period is split at every tariff version change ({@link Tariff#segments}).</li>
 *   <li>Each segment becomes instants at local midnight in the tariff's zone.</li>
 *   <li>Energy is read from the registers over the segment, or over each time-of-use band
 *       interval inside it. Register differences telescope, so the quantities on the lines
 *       add up to the metered consumption exactly.</li>
 *   <li>Tier thresholds are scaled by the segment's share of the period's days.</li>
 *   <li>Each line's amount is rounded once, HALF_EVEN, to the currency's minor unit; the
 *       invoice total is the sum of those amounts (ADR 001).</li>
 * </ol>
 */
public final class InvoiceCalculator {

    private static final int FACTOR_SCALE = 12;

    private InvoiceCalculator() {
    }

    public static List<InvoiceLine> calculate(Tariff tariff, BillingPeriod period, List<CumulativeRegister> registers) {
        ZoneId zone = tariff.timeZone();
        List<InvoiceLine> lines = new ArrayList<>();
        for (Segment segment : tariff.segments(period.start(), period.end())) {
            Instant from = midnight(segment.from(), zone);
            Instant to = midnight(segment.to(), zone);
            long days = ChronoUnit.DAYS.between(segment.from(), segment.to());
            switch (segment.version().energy()) {
                case TieredPricing tiered -> {
                    BigDecimal quantity = consumption(registers, from, to);
                    BigDecimal factor = days == period.days() ? BigDecimal.ONE
                            : BigDecimal.valueOf(days).divide(BigDecimal.valueOf(period.days()), FACTOR_SCALE,
                                    RoundingMode.HALF_EVEN);
                    for (TierQuantity tier : tiered.allocate(quantity, factor)) {
                        String range = tier.upTo() == null
                                ? "above " + plain(tier.from()) + " kWh"
                                : plain(tier.from()) + "–" + plain(tier.upTo()) + " kWh";
                        lines.add(line(lines.size() + 1, InvoiceLine.Kind.ENERGY,
                                "Energy, tier " + tier.position() + " (" + range + ")", segment,
                                "TIER_" + tier.position(), tier.quantity(), "kWh", tier.unitPrice(), tariff));
                    }
                }
                case TimeOfUsePricing tou -> {
                    Map<String, BigDecimal> perBand = new LinkedHashMap<>();
                    tou.bands().forEach(b -> perBand.put(b.name(), BigDecimal.ZERO));
                    for (BandInterval interval : tou.split(from, to, zone)) {
                        perBand.merge(interval.band(), consumption(registers, interval.from(), interval.to()),
                                BigDecimal::add);
                    }
                    for (TouBand band : tou.bands()) {
                        BigDecimal quantity = perBand.get(band.name());
                        if (quantity.signum() > 0) {
                            lines.add(line(lines.size() + 1, InvoiceLine.Kind.ENERGY, "Energy, " + band.name(),
                                    segment, band.name(), quantity, "kWh", band.unitPrice(), tariff));
                        }
                    }
                }
            }
            BigDecimal standing = segment.version().standingChargePerDay();
            if (standing.signum() > 0) {
                lines.add(line(lines.size() + 1, InvoiceLine.Kind.STANDING_CHARGE,
                        "Standing charge, " + days + (days == 1 ? " day" : " days"), segment, null,
                        BigDecimal.valueOf(days), "day", standing, tariff));
            }
        }
        return lines;
    }

    public static Money total(List<InvoiceLine> lines, Tariff tariff) {
        return Money.sum(lines.stream().map(InvoiceLine::amount).toList(), tariff.currency());
    }

    private static InvoiceLine line(int position, InvoiceLine.Kind kind, String description, Segment segment,
                                    String band, BigDecimal quantity, String unit, BigDecimal unitPrice, Tariff tariff) {
        // The one rounding point of the invoice: exact quantity × exact price, rounded once.
        return new InvoiceLine(position, kind, description, segment.version().id(), band, segment.from(),
                segment.to(), quantity, unit, unitPrice, Money.rounded(quantity.multiply(unitPrice), tariff.currency()));
    }

    private static BigDecimal consumption(List<CumulativeRegister> registers, Instant from, Instant to) {
        BigDecimal total = BigDecimal.ZERO.setScale(CumulativeRegister.SCALE);
        for (CumulativeRegister register : registers) {
            total = total.add(register.between(from, to));
        }
        return total;
    }

    private static Instant midnight(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone).toInstant();
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
