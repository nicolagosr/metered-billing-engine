package dev.meteredbilling.billing;

import static dev.meteredbilling.billing.Fixtures.BERLIN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.meteredbilling.consumption.CumulativeRegister;
import dev.meteredbilling.consumption.CumulativeRegister.Point;
import dev.meteredbilling.shared.money.Money;
import dev.meteredbilling.tariffs.EnergyPricing;
import dev.meteredbilling.tariffs.Tariff;
import dev.meteredbilling.tariffs.TariffVersion;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.IntStream;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Whatever the tariff history, the meters and the period: the energy on the invoice is the
 * metered energy to the micro-kWh, the standing charge covers every day once, each amount is
 * its line rounded once, and the total is the sum of the lines.
 */
class InvoiceCalculatorProperties {

    private static final LocalDate START = LocalDate.parse("2026-02-01");

    record Scenario(Tariff tariff, BillingPeriod period, List<CumulativeRegister> registers) {
    }

    @Provide
    Arbitrary<Scenario> scenarios() {
        Arbitrary<Integer> periodDays = Arbitraries.integers().between(1, 70);
        Arbitrary<TreeSet<Integer>> changeDays = Arbitraries.integers().between(1, 69).set().ofMaxSize(3).map(TreeSet::new);
        Arbitrary<List<Integer>> models = Arbitraries.integers().between(0, 1).list().ofSize(4);
        Arbitrary<String> currency = Arbitraries.of("EUR", "JPY", "BHD");
        Arbitrary<List<List<Integer>>> meters = Arbitraries.integers().between(0, 400_000)
                .list().ofMinSize(1).ofMaxSize(12).list().ofMinSize(0).ofMaxSize(3);
        return Combinators.combine(periodDays, changeDays, models, currency, meters)
                .as((days, changes, model, code, meterSteps) -> {
                    List<TariffVersion> versions = new ArrayList<>();
                    List<LocalDate> starts = new ArrayList<>();
                    starts.add(START.minusDays(10));
                    changes.forEach(c -> starts.add(START.plusDays(c)));
                    for (int i = 0; i < starts.size(); i++) {
                        EnergyPricing energy = model.get(i) == 0
                                ? Fixtures.tiers(String.valueOf(50 + 37 * i), "0.2817", "0.3391")
                                : Fixtures.peakOffPeak("0.3833", "0.2179");
                        versions.add(new TariffVersion(UUID.randomUUID(), starts.get(i),
                                new BigDecimal("0.4567").add(BigDecimal.valueOf(i, 2)), energy));
                    }
                    Tariff tariff = new Tariff(UUID.randomUUID(), "T", "t", Currency.getInstance(code), BERLIN,
                            versions, null);
                    BillingPeriod period = new BillingPeriod(START, START.plusDays(days));

                    List<CumulativeRegister> registers = new ArrayList<>();
                    for (List<Integer> steps : meterSteps) {
                        Instant first = START.minusDays(1).atStartOfDay(BERLIN).toInstant();
                        Instant last = period.end().plusDays(1).atStartOfDay(BERLIN).toInstant();
                        long span = last.getEpochSecond() - first.getEpochSecond();
                        List<Point> points = new ArrayList<>();
                        long wh = 5_000_000;
                        for (int k = 0; k < steps.size(); k++) {
                            wh += steps.get(k);
                            points.add(new Point(first.plusSeconds(span * k / steps.size()), BigDecimal.valueOf(wh, 3)));
                        }
                        points.add(new Point(last, BigDecimal.valueOf(wh + 777_777, 3)));
                        registers.add(new CumulativeRegister(UUID.randomUUID(), points));
                    }
                    return new Scenario(tariff, period, registers);
                });
    }

    @Property(tries = 300)
    void invoicesAreExact(@ForAll("scenarios") Scenario s) {
        List<InvoiceLine> lines = InvoiceCalculator.calculate(s.tariff(), s.period(), s.registers());

        Instant from = s.period().start().atStartOfDay(BERLIN).toInstant();
        Instant to = s.period().end().atStartOfDay(BERLIN).toInstant();
        BigDecimal metered = s.registers().stream().map(r -> r.between(from, to)).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal billedEnergy = lines.stream().filter(l -> l.kind() == InvoiceLine.Kind.ENERGY)
                .map(InvoiceLine::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal billedDays = lines.stream().filter(l -> l.kind() == InvoiceLine.Kind.STANDING_CHARGE)
                .map(InvoiceLine::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);

        assertThat(billedEnergy).as("energy billed = energy metered").isEqualByComparingTo(metered);
        assertThat(billedDays).as("every day charged once").isEqualByComparingTo(BigDecimal.valueOf(s.period().days()));

        Currency currency = s.tariff().currency();
        BigDecimal halfUnit = BigDecimal.ONE.movePointLeft(Money.minorUnits(currency)).divide(BigDecimal.TWO);
        for (InvoiceLine line : lines) {
            BigDecimal exact = line.quantity().multiply(line.unitPrice());
            assertThat(line.amount()).isEqualTo(Money.rounded(exact, currency));
            assertThat(line.amount().amount().subtract(exact).abs()).isLessThanOrEqualTo(halfUnit);
        }
        Money total = InvoiceCalculator.total(lines, s.tariff());
        assertThat(total.amount()).as("total = sum of the rounded lines")
                .isEqualByComparingTo(lines.stream().map(l -> l.amount().amount()).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertThat(lines).extracting(InvoiceLine::position)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, lines.size()).boxed().toList());
    }
}
