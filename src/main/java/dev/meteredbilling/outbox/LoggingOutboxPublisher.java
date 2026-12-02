package dev.meteredbilling.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The default publisher: writes each event to the log. Replace it with a bean of your own. */
class LoggingOutboxPublisher implements OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(LoggingOutboxPublisher.class);

    @Override
    public void publish(OutboxEvent event) {
        log.info("published {} {} for {} {}: {}", event.eventType(), event.eventId(), event.aggregateType(),
                event.aggregateId(), event.payload());
    }
}
