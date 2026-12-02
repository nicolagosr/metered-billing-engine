package dev.meteredbilling.shared.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.Currency;
import java.util.Objects;

/**
 * An amount of money in one currency, always at exactly the currency's minor-unit scale
 * (EUR 2, JPY 0, BHD 3).
 *
 * <p>The constructor never rounds: an amount with more decimals than the currency allows is
 * rejected. The only way to turn an exact, unrounded product (quantity × unit price) into
 * money is {@link #rounded(BigDecimal, Currency)}, which rounds {@link RoundingMode#HALF_EVEN}.
 * That makes the rounding point visible and searchable: see ADR 001.
 *
 * <p>Arithmetic between different currencies throws. There is no conversion.
 */
public record Money(BigDecimal amount, Currency currency) implements Comparable<Money> {

    /** Banker's rounding: unbiased over many lines, the usual choice for invoicing. */
    public static final RoundingMode ROUNDING = RoundingMode.HALF_EVEN;

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        int scale = minorUnits(currency);
        if (amount.scale() != scale) {
            try {
                amount = amount.setScale(scale, RoundingMode.UNNECESSARY);
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException(
                        amount.toPlainString() + " has more decimals than " + currency + " allows (" + scale + ")");
            }
        }
    }

    public static Money of(BigDecimal amount, Currency currency) {
        return new Money(amount, currency);
    }

    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), Currency.getInstance(currencyCode));
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    /**
     * The single rounding point of the system: an exact amount becomes money here, rounded
     * {@link #ROUNDING HALF_EVEN} to the currency's minor units.
     */
    public static Money rounded(BigDecimal exact, Currency currency) {
        return new Money(exact.setScale(minorUnits(currency), ROUNDING), currency);
    }

    /** ISO 4217 minor units. Currencies without one (gold, SDR, …) are not billable. */
    public static int minorUnits(Currency currency) {
        int digits = currency.getDefaultFractionDigits();
        if (digits < 0) {
            throw new IllegalArgumentException(currency + " has no minor unit and cannot be billed");
        }
        return digits;
    }

    public static Money sum(Collection<Money> amounts, Currency currency) {
        Money total = zero(currency);
        for (Money m : amounts) {
            total = total.plus(m);
        }
        return total;
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isGreaterThan(Money other) {
        return compareTo(other) > 0;
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return amount.compareTo(other.amount);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new CurrencyMismatchException(currency, other.currency);
        }
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency.getCurrencyCode();
    }
}
