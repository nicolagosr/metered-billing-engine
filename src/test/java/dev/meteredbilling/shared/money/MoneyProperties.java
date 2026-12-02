package dev.meteredbilling.shared.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.Size;

class MoneyProperties {

    @Provide
    Arbitrary<Currency> currencies() {
        return Arbitraries.of("EUR", "USD", "JPY", "CLP", "BHD", "GBP").map(Currency::getInstance);
    }

    @Provide
    Arbitrary<BigDecimal> exactAmounts() {
        return Arbitraries.bigDecimals()
                .between(new BigDecimal("-1000000"), new BigDecimal("1000000"))
                .ofScale(9);
    }

    @Property
    void roundingLandsOnTheMinorUnitAndMovesAtMostHalfAUnit(
            @ForAll("exactAmounts") BigDecimal exact, @ForAll("currencies") Currency currency) {
        Money money = Money.rounded(exact, currency);

        BigDecimal halfUnit = BigDecimal.ONE.movePointLeft(Money.minorUnits(currency)).divide(BigDecimal.TWO);
        assertThat(money.amount().scale()).isEqualTo(Money.minorUnits(currency));
        assertThat(money.amount().subtract(exact).abs()).isLessThanOrEqualTo(halfUnit);
    }

    @Property
    void roundingIsIdempotent(@ForAll("exactAmounts") BigDecimal exact, @ForAll("currencies") Currency currency) {
        Money once = Money.rounded(exact, currency);
        assertThat(Money.rounded(once.amount(), currency)).isEqualTo(once);
    }

    @Property
    void roundingIsSymmetricAroundZero(@ForAll("exactAmounts") BigDecimal exact, @ForAll("currencies") Currency currency) {
        assertThat(Money.rounded(exact.negate(), currency)).isEqualTo(Money.rounded(exact, currency).negate());
    }

    /**
     * What an invoice relies on: its total is the exact sum of its rounded lines, and that
     * total never drifts from the exact sum by more than half a unit per line.
     */
    @Property
    void lineRoundingBoundsTheDriftOfTheTotal(
            @ForAll @Size(min = 1, max = 40) List<@From("exactAmounts") BigDecimal> exactLines,
            @ForAll("currencies") Currency currency) {
        List<Money> lines = new ArrayList<>();
        BigDecimal exactTotal = BigDecimal.ZERO;
        for (BigDecimal exact : exactLines) {
            lines.add(Money.rounded(exact, currency));
            exactTotal = exactTotal.add(exact);
        }
        Money total = Money.sum(lines, currency);

        BigDecimal halfUnit = BigDecimal.ONE.movePointLeft(Money.minorUnits(currency)).divide(BigDecimal.TWO);
        assertThat(total.amount().subtract(exactTotal).abs())
                .isLessThanOrEqualTo(halfUnit.multiply(BigDecimal.valueOf(lines.size())));
        assertThat(total.amount())
                .isEqualByComparingTo(lines.stream().map(Money::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Property
    void additionIsExactAndReversible(
            @ForAll("exactAmounts") BigDecimal x, @ForAll("exactAmounts") BigDecimal y, @ForAll("currencies") Currency c) {
        Money a = Money.rounded(x, c);
        Money b = Money.rounded(y, c);
        assertThat(a.plus(b).minus(b)).isEqualTo(a);
        assertThat(a.plus(b)).isEqualTo(b.plus(a));
    }
}
