package dev.meteredbilling.tariffs;

import java.math.BigDecimal;
import java.time.LocalDate;

public record NewTariffVersion(LocalDate effectiveFrom, BigDecimal standingChargePerDay, EnergyPricing energy) {

    public NewTariffVersion {
        if (effectiveFrom == null) {
            throw new IllegalArgumentException("effectiveFrom is required");
        }
        Prices.requireUnitPrice(standingChargePerDay, "standing charge per day");
        if (energy == null) {
            throw new IllegalArgumentException("energy pricing is required");
        }
    }
}
