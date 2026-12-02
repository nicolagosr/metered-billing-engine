package dev.meteredbilling.billing;

import dev.meteredbilling.shared.money.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One priced quantity: energy in a tier or time-of-use band, or days of standing charge, for
 * one tariff version's segment of the period. {@code amount} is {@code quantity × unitPrice}
 * rounded HALF_EVEN to the currency's minor unit, the only rounding on an invoice.
 */
public record InvoiceLine(int position, Kind kind, String description, UUID tariffVersionId, String band,
                          LocalDate segmentStart, LocalDate segmentEnd, BigDecimal quantity, String unit,
                          BigDecimal unitPrice, Money amount) {

    public enum Kind { ENERGY, STANDING_CHARGE }
}
