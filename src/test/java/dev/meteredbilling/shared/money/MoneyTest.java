package dev.meteredbilling.shared.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoneyTest {

    private static final Currency EUR = Currency.getInstance("EUR");
    private static final Currency JPY = Currency.getInstance("JPY");

    @ParameterizedTest(name = "{0} has {1} minor units")
    @CsvSource({"EUR, 2", "USD, 2", "JPY, 0", "CLP, 0", "KRW, 0", "BHD, 3", "KWD, 3"})
    void minorUnitsFollowIso4217(String code, int digits) {
        assertThat(Money.minorUnits(Currency.getInstance(code))).isEqualTo(digits);
        assertThat(Money.of("1", code).amount().scale()).isEqualTo(digits);
    }

    @Test
    @DisplayName("currencies without a minor unit (gold, SDR) are not billable")
    void noMinorUnit() {
        assertThatThrownBy(() -> Money.zero(Currency.getInstance("XAU")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("the constructor normalises scale but never rounds")
    void constructorNeverRounds() {
        assertThat(Money.of("12.5", "EUR").amount()).isEqualByComparingTo("12.50").hasScaleOf(2);
        assertThat(Money.of("12.5000", "EUR")).isEqualTo(Money.of("12.50", "EUR"));
        assertThatThrownBy(() -> Money.of("12.345", "EUR"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("more decimals");
        assertThatThrownBy(() -> Money.of("100.5", "JPY")).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "{0} {1} rounds HALF_EVEN to {2}")
    @CsvSource({
            "0.125, EUR, 0.12",
            "0.135, EUR, 0.14",
            "0.1250001, EUR, 0.13",
            "-0.125, EUR, -0.12",
            "2.5, JPY, 2",
            "3.5, JPY, 4",
            "1.0005, BHD, 1.000",
            "1.0015, BHD, 1.002"})
    void roundsHalfEven(String exact, String code, String expected) {
        Money rounded = Money.rounded(new BigDecimal(exact), Currency.getInstance(code));
        assertThat(rounded.amount()).isEqualByComparingTo(expected);
        assertThat(rounded.amount().scale()).isEqualTo(Money.minorUnits(Currency.getInstance(code)));
    }

    @Test
    @DisplayName("rounding per line can differ from rounding the sum: the rounding point matters")
    void roundingPointMatters() {
        BigDecimal exactLine = new BigDecimal("0.005");
        List<Money> lines = List.of(
                Money.rounded(exactLine, EUR), Money.rounded(exactLine, EUR), Money.rounded(exactLine, EUR));

        assertThat(Money.sum(lines, EUR)).isEqualTo(Money.of("0.00", "EUR"));
        assertThat(Money.rounded(exactLine.multiply(BigDecimal.valueOf(3)), EUR)).isEqualTo(Money.of("0.02", "EUR"));
    }

    @Test
    void arithmetic() {
        Money a = Money.of("10.10", "EUR");
        Money b = Money.of("0.95", "EUR");

        assertThat(a.plus(b)).isEqualTo(Money.of("11.05", "EUR"));
        assertThat(b.minus(a)).isEqualTo(Money.of("-9.15", "EUR"));
        assertThat(b.minus(a).isNegative()).isTrue();
        assertThat(a.negate().negate()).isEqualTo(a);
        assertThat(a.isGreaterThan(b)).isTrue();
        assertThat(Money.zero(JPY).isZero()).isTrue();
        assertThat(a.toString()).isEqualTo("10.10 EUR");
    }

    @Test
    @DisplayName("mixing currencies throws instead of converting")
    void currencyMismatch() {
        Money eur = Money.of("1.00", "EUR");
        Money jpy = Money.of("1", "JPY");

        assertThatThrownBy(() -> eur.plus(jpy)).isInstanceOf(CurrencyMismatchException.class);
        assertThatThrownBy(() -> eur.compareTo(jpy)).isInstanceOf(CurrencyMismatchException.class);
        assertThatThrownBy(() -> Money.sum(List.of(eur), JPY)).isInstanceOf(CurrencyMismatchException.class);
    }
}
