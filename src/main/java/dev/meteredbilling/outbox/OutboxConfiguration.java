package dev.meteredbilling.outbox;

import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OutboxProperties.class)
class OutboxConfiguration {

    /** The relay uses the application's {@link OutboxPublisher} bean, or logs events if there is none. */
    @Bean
    OutboxRelay outboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions,
                            ObjectProvider<OutboxPublisher> publisher, OutboxProperties properties, Clock clock) {
        return new OutboxRelay(jdbc, transactions, publisher.getIfAvailable(LoggingOutboxPublisher::new), properties,
                clock);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(prefix = "billing.outbox.relay", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class Polling {

        private final OutboxRelay relay;

        Polling(OutboxRelay relay) {
            this.relay = relay;
        }

        @Scheduled(fixedDelayString = "${billing.outbox.relay.poll-interval:1s}")
        void poll() {
            while (relay.publishPending() > 0) {
                // Drain the backlog before sleeping again.
            }
        }
    }
}
