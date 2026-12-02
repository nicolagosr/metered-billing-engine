package dev.meteredbilling.outbox;

import static dev.meteredbilling.shared.Timestamps.utc;

import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes pending events. Each run claims a batch with {@code FOR UPDATE SKIP LOCKED}, so any
 * number of relays (threads or instances) can run at once and never claim the same row; it
 * publishes each claimed event, and records the outcome before committing.
 *
 * <p>Delivery is at least once: if the commit fails after a successful publish, the event is
 * published again by a later run. Order is kept per aggregate: an event is not claimed while an
 * older event of the same aggregate is still pending, so a failing {@code invoice.issued} holds
 * back that invoice's {@code invoice.paid} instead of being overtaken by it.
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    static final String CLAIM = """
            SELECT %s
              FROM outbox_events e
             WHERE e.published_at IS NULL
               AND e.next_attempt_at <= ?
               AND NOT EXISTS (SELECT 1 FROM outbox_events older
                                WHERE older.aggregate_id = e.aggregate_id
                                  AND older.id < e.id
                                  AND older.published_at IS NULL)
             ORDER BY e.next_attempt_at, e.id
             LIMIT ?
             FOR UPDATE SKIP LOCKED
            """.formatted(JdbcOutbox.COLUMNS.replace("payload::text", "e.payload::text"));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final OutboxPublisher publisher;
    private final OutboxProperties properties;
    private final Clock clock;

    public OutboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions, OutboxPublisher publisher,
                       OutboxProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.publisher = publisher;
        this.properties = properties;
        this.clock = clock;
    }

    /** Runs one batch and returns how many events were published. */
    public int publishPending() {
        Integer published = tx.execute(status -> {
            List<OutboxEvent> claimed = jdbc.query(CLAIM, JdbcOutbox.MAPPER, utc(clock.instant()), properties.batchSize());
            int ok = 0;
            for (OutboxEvent event : claimed) {
                try {
                    publisher.publish(event);
                    jdbc.update("""
                            UPDATE outbox_events
                               SET published_at = clock_timestamp(), attempts = attempts + 1, last_error = NULL
                             WHERE id = ?
                            """, event.id());
                    ok++;
                } catch (Exception e) {
                    int attempts = event.attempts() + 1;
                    log.warn("publishing {} {} failed (attempt {}): {}", event.eventType(), event.eventId(), attempts,
                            e.toString());
                    jdbc.update("""
                            UPDATE outbox_events
                               SET attempts = ?, next_attempt_at = ?, last_error = ?
                             WHERE id = ?
                            """, attempts, utc(clock.instant().plus(properties.backoffAfter(attempts))),
                            truncate(e.toString()), event.id());
                }
            }
            return ok;
        });
        return published == null ? 0 : published;
    }

    private static String truncate(String message) {
        return message.length() <= 1000 ? message : message.substring(0, 1000);
    }
}
