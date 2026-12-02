package dev.meteredbilling.shared.money;

import java.util.Currency;

/** Two amounts in different currencies met in one operation. There is no implicit conversion. */
public class CurrencyMismatchException extends IllegalArgumentException {

    public CurrencyMismatchException(Currency expected, Currency actual) {
        super("currency mismatch: expected " + expected + ", got " + actual);
    }
}
