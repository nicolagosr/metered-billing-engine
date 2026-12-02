package dev.meteredbilling.accounts;

import java.time.Instant;
import java.util.UUID;

/** A device with a cumulative register in {@code unit} (kWh). */
public record Meter(UUID id, UUID accountId, String serialNumber, String unit, Instant createdAt) {
}
