package dev.meteredbilling.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxIT extends IntegrationTest {

    @Autowired
    Outbox outbox;
    @Autowired
    PlatformTransactionManager transactions;

    private TransactionTemplate tx;
    private MutableClock clock;
    private final OutboxProperties properties =
            new OutboxProperties(false, Duration.ofSeconds(1), 50, Duration.ofSeconds(2), Duration.ofSeconds(30));

    record Payload(String note) {
    }

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactions);
        // The database's now() stamps next_attempt_at; start the relay's clock just after it.
        clock = new MutableClock(Instant.now().plusSeconds(2).truncatedTo(ChronoUnit.SECONDS));
    }

    private OutboxRelay relay(OutboxPublisher publisher) {
        return new OutboxRelay(jdbc, transactions, publisher, properties, clock);
    }

    private void append(UUID aggregate, String type) {
        tx.executeWithoutResult(s -> outbox.append(type, "invoice", aggregate, new Payload(type)));
    }

    @Test
    @DisplayName("an event can only be written inside the transaction of the change it describes")
    void requiresTransaction() {
        assertThatThrownBy(() -> outbox.append("invoice.issued", "invoice", UUID.randomUUID(), new Payload("x")))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @DisplayName("a rolled-back transaction leaves no event behind")
    void rollbackLeavesNothing() {
        UUID aggregate = UUID.randomUUID();
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            outbox.append("invoice.issued", "invoice", aggregate, new Payload("x"));
            throw new IllegalStateException("the business change failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(outbox.events(aggregate)).isEmpty();
    }

    @Test
    @DisplayName("the relay publishes pending events once and records published_at")
    void publishes() {
        UUID aggregate = UUID.randomUUID();
        append(aggregate, "invoice.issued");
        List<OutboxEvent> seen = new CopyOnWriteArrayList<>();

        assertThat(relay(seen::add).publishPending()).isEqualTo(1);
        assertThat(relay(seen::add).publishPending()).isZero();

        assertThat(seen).singleElement().satisfies(e -> {
            assertThat(e.eventType()).isEqualTo("invoice.issued");
            assertThat(e.payload()).isEqualTo("{\"note\": \"invoice.issued\"}");
        });
        assertThat(outbox.events(aggregate)).singleElement().satisfies(e -> {
            assertThat(e.publishedAt()).isNotNull();
            assertThat(e.attempts()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("a failed publish is retried after an exponential backoff, then succeeds")
    void retriesWithBackoff() {
        UUID aggregate = UUID.randomUUID();
        append(aggregate, "invoice.issued");
        AtomicInteger calls = new AtomicInteger();
        OutboxRelay flaky = relay(e -> {
            if (calls.incrementAndGet() <= 2) {
                throw new IllegalStateException("broker down");
            }
        });

        assertThat(flaky.publishPending()).isZero();
        OutboxEvent afterFirst = outbox.events(aggregate).getFirst();
        assertThat(afterFirst.attempts()).isEqualTo(1);
        assertThat(afterFirst.lastError()).contains("broker down");
        assertThat(afterFirst.nextAttemptAt()).isEqualTo(clock.instant().plus(Duration.ofSeconds(2)));

        assertThat(flaky.publishPending()).as("not due yet").isZero();
        assertThat(calls).hasValue(1);

        clock.advance(Duration.ofSeconds(2));
        assertThat(flaky.publishPending()).isZero();
        assertThat(outbox.events(aggregate).getFirst().nextAttemptAt())
                .as("second failure waits twice as long").isEqualTo(clock.instant().plus(Duration.ofSeconds(4)));

        clock.advance(Duration.ofSeconds(4));
        assertThat(flaky.publishPending()).isEqualTo(1);
        OutboxEvent published = outbox.events(aggregate).getFirst();
        assertThat(published.attempts()).isEqualTo(3);
        assertThat(published.publishedAt()).isNotNull();
        assertThat(published.lastError()).isNull();
    }

    @Test
    @DisplayName("backoff doubles up to its ceiling")
    void backoffCeiling() {
        assertThat(properties.backoffAfter(1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.backoffAfter(3)).isEqualTo(Duration.ofSeconds(8));
        assertThat(properties.backoffAfter(10)).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.backoffAfter(1000)).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    @DisplayName("events of one aggregate are published in order: a failing one holds back the next")
    void perAggregateOrder() {
        UUID stuck = UUID.randomUUID();
        UUID healthy = UUID.randomUUID();
        append(stuck, "invoice.issued");
        append(stuck, "invoice.paid");
        append(healthy, "invoice.issued");
        List<String> published = new CopyOnWriteArrayList<>();
        OutboxRelay relay = relay(e -> {
            if (e.aggregateId().equals(stuck) && e.eventType().equals("invoice.issued") && published.size() < 5) {
                throw new IllegalStateException("rejected");
            }
            published.add(e.aggregateId() + " " + e.eventType());
        });

        relay.publishPending();
        clock.advance(Duration.ofMinutes(1));
        relay.publishPending();

        assertThat(published).containsExactly(healthy + " invoice.issued");
        assertThat(outbox.events(stuck)).allSatisfy(e -> assertThat(e.publishedAt()).isNull());
        assertThat(outbox.events(stuck).get(1).attempts()).as("never even tried").isZero();
    }

    @Test
    @DisplayName("four relays racing over 200 events publish each exactly once (FOR UPDATE SKIP LOCKED)")
    void concurrentRelays() throws Exception {
        for (int i = 0; i < 200; i++) {
            append(UUID.randomUUID(), "invoice.issued");
        }
        Map<UUID, AtomicInteger> deliveries = new ConcurrentHashMap<>();
        OutboxPublisher slow = e -> {
            deliveries.computeIfAbsent(e.eventId(), k -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(2);
        };
        List<Callable<Integer>> relays = new ArrayList<>();
        for (int r = 0; r < 4; r++) {
            OutboxRelay relay = relay(slow);
            relays.add(() -> {
                int total = 0;
                for (int n; (n = relay.publishPending()) > 0; ) {
                    total += n;
                }
                return total;
            });
        }

        List<Object> published = race(relays);

        assertThat(published.stream().mapToInt(o -> (Integer) o).sum()).isEqualTo(200);
        assertThat(published).as("the work was actually shared").filteredOn(o -> (Integer) o > 0).hasSizeGreaterThan(1);
        assertThat(deliveries).hasSize(200);
        assertThat(deliveries.values()).allSatisfy(n -> assertThat(n).hasValue(1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class))
                .isZero();
    }
}
