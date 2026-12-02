package dev.meteredbilling.outbox;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.util.UUID;

/**
 * A stored event. {@code eventId} is the deduplication key for consumers: delivery is at least
 * once, so a consumer that has seen an id must ignore it.
 */
public record OutboxEvent(long id, UUID eventId, String eventType, String aggregateType, UUID aggregateId,
                          @JsonRawValue String payload, Instant createdAt, int attempts, Instant nextAttemptAt,
                          String lastError, Instant publishedAt) {
}
