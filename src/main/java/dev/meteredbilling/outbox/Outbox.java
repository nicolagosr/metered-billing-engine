package dev.meteredbilling.outbox;

import java.util.List;
import java.util.UUID;

public interface Outbox {

    /**
     * Writes an event in the caller's transaction ({@code Propagation.MANDATORY}): it commits
     * with the state change it describes, or not at all. {@code payload} is serialised to JSON.
     */
    void append(String eventType, String aggregateType, UUID aggregateId, Object payload);

    List<OutboxEvent> events(UUID aggregateId);

    List<OutboxEvent> recent(int limit);
}
