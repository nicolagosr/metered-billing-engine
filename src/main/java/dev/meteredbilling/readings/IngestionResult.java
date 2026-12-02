package dev.meteredbilling.readings;

/** The stored reading, and whether this call stored it or replayed an earlier call. */
public record IngestionResult(MeterReading reading, boolean replayed) {
}
