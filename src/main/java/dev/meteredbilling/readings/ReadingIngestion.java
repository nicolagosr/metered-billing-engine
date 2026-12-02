package dev.meteredbilling.readings;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ReadingIngestion {

    /**
     * Stores a reading, or returns the one already stored under the same
     * {@code (meterId, deviceReadingId)} if the payload is the same.
     *
     * @throws dev.meteredbilling.shared.IdempotencyConflictException same id, different payload
     */
    IngestionResult ingest(UUID meterId, ReadingSubmission submission);

    /**
     * Applies each item in its own transaction, so one conflicting item does not undo the
     * others. Items are applied per meter in {@code readAt} order, which makes classification
     * independent of how the gateway ordered the payload; results come back in request order.
     */
    BatchResult ingestBatch(List<BatchReading> readings);

    List<MeterReading> readings(UUID meterId, ReadingStatus status);

    /**
     * The valid readings that bound and cover {@code [from, to]}: the last one at or before
     * {@code from}, every one strictly inside, and the first one at or after {@code to}.
     */
    List<MeterReading> validReadingsCovering(UUID meterId, Instant from, Instant to);
}
