package dev.meteredbilling.readings;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A cumulative register reading as stored: the register stood at {@code value} kWh at {@code readAt}. */
public record MeterReading(UUID id, UUID meterId, String deviceReadingId, Instant readAt, BigDecimal value,
                           ReadingStatus status, Anomaly anomaly, Instant receivedAt) {

    /** Same idempotency key, same reading: equal instant and numerically equal value. */
    boolean samePayloadAs(ReadingSubmission submission) {
        return readAt.equals(submission.readAt().toInstant()) && value.compareTo(submission.value()) == 0;
    }
}
