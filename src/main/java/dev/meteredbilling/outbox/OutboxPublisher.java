package dev.meteredbilling.outbox;

/**
 * Where events go: a broker, a webhook, a log. Throwing means "not delivered"; the relay
 * records the error and retries the event later with exponential backoff.
 */
@FunctionalInterface
public interface OutboxPublisher {

    void publish(OutboxEvent event) throws Exception;
}
