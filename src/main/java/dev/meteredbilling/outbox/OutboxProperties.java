package dev.meteredbilling.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param enabled      whether the scheduled relay runs in this instance
 * @param pollInterval delay between relay runs
 * @param batchSize    events claimed per run
 * @param backoffBase  delay before the first retry; doubles with every failed attempt
 * @param backoffMax   ceiling for the retry delay
 */
@ConfigurationProperties("billing.outbox.relay")
public record OutboxProperties(boolean enabled, Duration pollInterval, int batchSize, Duration backoffBase,
                               Duration backoffMax) {

    public OutboxProperties {
        pollInterval = pollInterval == null ? Duration.ofSeconds(1) : pollInterval;
        batchSize = batchSize <= 0 ? 100 : batchSize;
        backoffBase = backoffBase == null ? Duration.ofSeconds(1) : backoffBase;
        backoffMax = backoffMax == null ? Duration.ofMinutes(5) : backoffMax;
    }

    /** Delay after the {@code attempts}-th failure: base × 2^(attempts-1), capped. */
    Duration backoffAfter(int attempts) {
        Duration delay = backoffBase;
        for (int i = 1; i < attempts && delay.compareTo(backoffMax) < 0; i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(backoffMax) > 0 ? backoffMax : delay;
    }
}
