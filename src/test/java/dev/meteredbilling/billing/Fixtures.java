package dev.meteredbilling.billing;

import dev.meteredbilling.consumption.CumulativeRegister;
import dev.meteredbilling.consumption.CumulativeRegister.Point;
import dev.meteredbilling.tariffs.DailyWindow;
import dev.meteredbilling.tariffs.EnergyPricing;
import dev.meteredbilling.tariffs.Tariff;
import dev.meteredbilling.tariffs.TariffVersion;
import dev.meteredbilling.tariffs.TieredPricing;
import dev.meteredbilling.tariffs.TimeOfUsePricing;
import dev.meteredbilling.tariffs.TimeOfUsePricing.TouBand;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

/** Pure test data for the calculator: tariffs and registers without a database. */
final class Fixtures {

    static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private Fixtures() {
    }

    static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    static LocalDate date(String iso) {
        return LocalDate.parse(iso);
    }

    record V(String effectiveFrom, String standing, EnergyPricing energy) {
    }

    static Tariff tariff(String currency, V... versions) {
        List<TariffVersion> list = new ArrayList<>();
        for (V v : versions) {
            list.add(new TariffVersion(UUID.randomUUID(), date(v.effectiveFrom()), d(v.standing()), v.energy()));
        }
        return new Tariff(UUID.randomUUID(), "T", "test", Currency.getInstance(currency), BERLIN, list, null);
    }

    static TieredPricing tiers(String upTo, String first, String rest) {
        return new TieredPricing(List.of(new TieredPricing.Tier(d(upTo), d(first)), new TieredPricing.Tier(null, d(rest))));
    }

    static TimeOfUsePricing peakOffPeak(String peak, String offPeak) {
        return new TimeOfUsePricing(List.of(
                new TouBand("PEAK", d(peak), List.of(new DailyWindow(LocalTime.of(7, 0), LocalTime.of(22, 0)))),
                new TouBand("OFF_PEAK", d(offPeak), List.of(new DailyWindow(LocalTime.of(22, 0), LocalTime.of(7, 0))))));
    }

    /** A register that grows by exactly {@code kwhPerHour} every hour from {@code from} to {@code to}. */
    static CumulativeRegister steady(Instant from, Instant to, String kwhPerHour) {
        long hours = Duration.between(from, to).toHours();
        return new CumulativeRegister(UUID.randomUUID(), List.of(
                new Point(from, d("1000")),
                new Point(to, d("1000").add(d(kwhPerHour).multiply(BigDecimal.valueOf(hours))))));
    }

    static Instant midnight(String date) {
        return date(date).atStartOfDay(BERLIN).toInstant();
    }
}
