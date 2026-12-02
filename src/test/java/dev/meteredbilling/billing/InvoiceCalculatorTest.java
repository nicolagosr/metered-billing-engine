package dev.meteredbilling.billing;

import static dev.meteredbilling.billing.Fixtures.d;
import static dev.meteredbilling.billing.Fixtures.date;
import static dev.meteredbilling.billing.Fixtures.midnight;
import static dev.meteredbilling.billing.Fixtures.peakOffPeak;
import static dev.meteredbilling.billing.Fixtures.steady;
import static dev.meteredbilling.billing.Fixtures.tariff;
import static dev.meteredbilling.billing.Fixtures.tiers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.meteredbilling.billing.Fixtures.V;
import dev.meteredbilling.consumption.CumulativeRegister;
import dev.meteredbilling.consumption.ReadingsIncompleteException;
import dev.meteredbilling.shared.money.Money;
import dev.meteredbilling.tariffs.NoTariffInEffectException;
import dev.meteredbilling.tariffs.Tariff;
import dev.meteredbilling.tariffs.TieredPricing;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class InvoiceCalculatorTest {

    private static final BillingPeriod JANUARY = new BillingPeriod(date("2026-01-01"), date("2026-02-01"));

    /** A steady register around January: 744 hours, so 0.25 kWh an hour is 186 kWh. */
    private static CumulativeRegister january(String kwhPerHour) {
        return steady(midnight("2025-12-31"), midnight("2026-02-02"), kwhPerHour);
    }

    private static Money eur(String amount) {
        return Money.of(amount, "EUR");
    }

    @Test
    @DisplayName("tiered: 186 kWh over 100 kWh at 0.28, the rest at 0.34, plus 31 days of standing charge")
    void tiered() {
        Tariff tariff = tariff("EUR", new V("2026-01-01", "0.45", tiers("100", "0.28", "0.34")));

        List<InvoiceLine> lines = InvoiceCalculator.calculate(tariff, JANUARY, List.of(january("0.25")));

        assertThat(lines).extracting(InvoiceLine::band, l -> l.quantity().stripTrailingZeros().toPlainString(),
                        InvoiceLine::amount)
                .containsExactly(
                        tuple("TIER_1", "100", eur("28.00")),
                        tuple("TIER_2", "86", eur("29.24")),
                        tuple(null, "31", eur("13.95")));
        assertThat(InvoiceCalculator.total(lines, tariff)).isEqualTo(eur("71.19"));
        assertThat(lines).extracting(InvoiceLine::position).containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("a tariff change mid-period splits the period, and scales the tier allowance by days")
    void splitAcrossVersions() {
        Tariff tariff = tariff("EUR",
                new V("2025-01-01", "0.40", tiers("100", "0.28", "0.34")),
                new V("2026-01-15", "0.50", peakOffPeak("0.38", "0.22")));

        List<InvoiceLine> lines = InvoiceCalculator.calculate(tariff, JANUARY, List.of(january("0.25")));

        // 1–15 Jan: 14 days, 84 kWh; the 100 kWh block is scaled to 100 × 14/31 = 45.161290.
        assertThat(lines.get(0).band()).isEqualTo("TIER_1");
        assertThat(lines.get(0).quantity()).isEqualByComparingTo("45.161290");
        assertThat(lines.get(1).quantity()).isEqualByComparingTo("38.838710");
        assertThat(lines.get(2).description()).isEqualTo("Standing charge, 14 days");
        assertThat(lines.get(2).amount()).isEqualTo(eur("5.60"));
        // 15 Jan – 1 Feb: 17 days at 15 h peak and 9 h off-peak a day.
        assertThat(lines.subList(3, 6)).extracting(InvoiceLine::band, l -> l.quantity().stripTrailingZeros().toPlainString())
                .containsExactly(
                        tuple("PEAK", "63.75"),
                        tuple("OFF_PEAK", "38.25"),
                        tuple(null, "17"));
        assertThat(lines).extracting(InvoiceLine::segmentStart)
                .containsExactly(date("2026-01-01"), date("2026-01-01"), date("2026-01-01"),
                        date("2026-01-15"), date("2026-01-15"), date("2026-01-15"));
        assertThat(lines.stream().filter(l -> l.kind() == InvoiceLine.Kind.ENERGY)
                .map(InvoiceLine::quantity).reduce(BigDecimal.ZERO, BigDecimal::add))
                .as("no kWh lost or invented by the split").isEqualByComparingTo("186");
    }

    @Test
    @DisplayName("time-of-use over the March DST change: a 743-hour month, 465 h peak, 278 h off-peak")
    void timeOfUseAcrossDst() {
        Tariff tariff = tariff("EUR", new V("2026-01-01", "0", peakOffPeak("0.38", "0.22")));
        BillingPeriod march = new BillingPeriod(date("2026-03-01"), date("2026-04-01"));
        CumulativeRegister oneKwhPerHour = steady(midnight("2026-02-28"), midnight("2026-04-02"), "1");

        List<InvoiceLine> lines = InvoiceCalculator.calculate(tariff, march, List.of(oneKwhPerHour));

        assertThat(lines).extracting(InvoiceLine::band, l -> l.quantity().stripTrailingZeros().toPlainString(),
                        InvoiceLine::amount)
                .containsExactly(
                        tuple("PEAK", "465", eur("176.70")),
                        tuple("OFF_PEAK", "278", eur("61.16")));
    }

    @Test
    @DisplayName("several meters on one account are summed before tiers are applied")
    void severalMeters() {
        Tariff tariff = tariff("EUR", new V("2026-01-01", "0", tiers("100", "0.28", "0.34")));

        List<InvoiceLine> lines = InvoiceCalculator.calculate(tariff, JANUARY,
                List.of(january("0.1"), january("0.1")));

        assertThat(lines).extracting(l -> l.quantity().stripTrailingZeros().toPlainString())
                .containsExactly("100", "48.8");
    }

    @Test
    @DisplayName("JPY has no minor unit: amounts round HALF_EVEN to whole yen")
    void yen() {
        Tariff tariff = tariff("JPY", new V("2026-01-01", "0", TieredPricing.flat(d("30.5"))));
        CumulativeRegister register = steady(midnight("2025-12-31"), midnight("2026-02-02"), "0.5");

        List<InvoiceLine> lines = InvoiceCalculator.calculate(tariff,
                new BillingPeriod(date("2026-01-01"), date("2026-01-02")), List.of(register));

        // 24 h × 0.5 kWh = 12 kWh × 30.5 = 366 exactly; one hour less would be 350.75 → 351.
        assertThat(lines).singleElement().satisfies(l -> assertThat(l.amount()).isEqualTo(Money.of("366", "JPY")));
    }

    @Test
    @DisplayName("each line is rounded on its own, and the total is the sum of the rounded lines")
    void roundingPerLine() {
        // Three days at 0.005 EUR/day: one line of 0.015, rounded HALF_EVEN to 0.02.
        Tariff tariff = tariff("EUR", new V("2026-01-01", "0.005", TieredPricing.flat(d("0.005"))));
        CumulativeRegister oneKwh = new CumulativeRegister(UUID.randomUUID(), List.of(
                new CumulativeRegister.Point(midnight("2026-01-01"), d("0")),
                new CumulativeRegister.Point(midnight("2026-01-04"), d("1"))));

        List<InvoiceLine> lines = InvoiceCalculator.calculate(tariff,
                new BillingPeriod(date("2026-01-01"), date("2026-01-04")), List.of(oneKwh));

        // Energy: 1 kWh × 0.005 = 0.005 → 0.00 (HALF_EVEN, 0 is even). Standing: 3 × 0.005 = 0.015 → 0.02.
        assertThat(lines).extracting(InvoiceLine::amount).containsExactly(eur("0.00"), eur("0.02"));
        assertThat(InvoiceCalculator.total(lines, tariff)).isEqualTo(eur("0.02"));
    }

    @Test
    @DisplayName("an account without meters pays the standing charge only")
    void noMeters() {
        Tariff tariff = tariff("EUR", new V("2026-01-01", "0.45", tiers("100", "0.28", "0.34")));

        assertThat(InvoiceCalculator.calculate(tariff, JANUARY, List.of()))
                .singleElement().satisfies(l -> assertThat(l.kind()).isEqualTo(InvoiceLine.Kind.STANDING_CHARGE));
    }

    @Test
    @DisplayName("refuses a period the readings do not cover, or one before the tariff")
    void refusals() {
        Tariff tariff = tariff("EUR", new V("2026-01-01", "0.45", tiers("100", "0.28", "0.34")));
        CumulativeRegister shortRegister = steady(midnight("2025-12-31"), midnight("2026-01-20"), "1");

        assertThatThrownBy(() -> InvoiceCalculator.calculate(tariff, JANUARY, List.of(shortRegister)))
                .isInstanceOf(ReadingsIncompleteException.class);
        assertThatThrownBy(() -> InvoiceCalculator.calculate(tariff,
                new BillingPeriod(date("2025-12-01"), date("2026-01-01")), List.of()))
                .isInstanceOf(NoTariffInEffectException.class);
    }

    @Test
    void periodValidation() {
        assertThatThrownBy(() -> new BillingPeriod(date("2026-01-01"), date("2026-01-01")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BillingPeriod(date("2026-01-01"), date("2027-01-03")))
                .hasMessageContaining("at most 366 days");
    }
}
