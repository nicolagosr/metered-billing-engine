package dev.meteredbilling.tariffs;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One immutable version of a tariff, in force from local midnight of {@code effectiveFrom} in
 * the tariff's time zone until the next version takes over.
 */
public record TariffVersion(UUID id, LocalDate effectiveFrom, BigDecimal standingChargePerDay, EnergyPricing energy) {
}
