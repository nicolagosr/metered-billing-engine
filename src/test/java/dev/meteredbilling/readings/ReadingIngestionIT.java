package dev.meteredbilling.readings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.accounts.MeterNotFoundException;
import dev.meteredbilling.readings.BatchResult.Item;
import dev.meteredbilling.readings.BatchResult.Outcome;
import dev.meteredbilling.shared.Constraints;
import dev.meteredbilling.shared.IdempotencyConflictException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class ReadingIngestionIT extends IntegrationTest {

    private int count(Meter meter) {
        return jdbc.queryForObject("SELECT count(*) FROM meter_readings WHERE meter_id = ?", Integer.class, meter.id());
    }

    @Nested
    @DisplayName("idempotency on (meter, device reading id)")
    class Idempotency {

        @Test
        @DisplayName("an exact replay returns the stored reading and writes nothing")
        void exactReplay() {
            Meter meter = aMeter();
            IngestionResult first = read(meter, "r-1", "2026-01-01T00:00:00Z", "100.5");
            IngestionResult replay = read(meter, "r-1", "2026-01-01T01:00:00+01:00", "100.500");

            assertThat(first.replayed()).isFalse();
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.reading()).isEqualTo(first.reading());
            assertThat(count(meter)).isEqualTo(1);
        }

        @Test
        @DisplayName("the same id with a different value or instant is a conflict, and changes nothing")
        void differentPayload() {
            Meter meter = aMeter();
            read(meter, "r-1", "2026-01-01T00:00:00Z", "100.5");

            assertThatThrownBy(() -> read(meter, "r-1", "2026-01-01T00:00:00Z", "100.6"))
                    .isInstanceOf(IdempotencyConflictException.class);
            assertThatThrownBy(() -> read(meter, "r-1", "2026-01-01T00:00:01Z", "100.5"))
                    .isInstanceOf(IdempotencyConflictException.class);
            assertThat(count(meter)).isEqualTo(1);
        }

        @Test
        @DisplayName("device reading ids are scoped to their meter")
        void scopedToMeter() {
            Meter a = aMeter();
            Meter b = aMeter();

            assertThat(read(a, "r-1", "2026-01-01T00:00:00Z", "1").replayed()).isFalse();
            assertThat(read(b, "r-1", "2026-01-01T00:00:00Z", "2").replayed()).isFalse();
        }

        @Test
        @DisplayName("16 concurrent deliveries of one reading store exactly one row")
        void concurrentReplays() throws Exception {
            Meter meter = aMeter();
            List<Callable<IngestionResult>> deliveries = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                deliveries.add(() -> read(meter, "r-1", "2026-01-01T00:00:00Z", "100.5"));
            }

            List<Object> outcomes = race(deliveries);

            assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(IngestionResult.class));
            assertThat(outcomes).map(o -> ((IngestionResult) o).reading().id()).containsOnly(
                    ((IngestionResult) outcomes.getFirst()).reading().id());
            assertThat(outcomes).filteredOn(o -> !((IngestionResult) o).replayed()).hasSize(1);
            assertThat(count(meter)).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("out-of-order arrival and anomalies")
    class Classification {

        @Test
        @DisplayName("consistent readings are valid in whatever order they arrive")
        void outOfOrder() {
            Meter meter = aMeter();
            read(meter, "r-3", "2026-01-03T00:00:00Z", "130");
            read(meter, "r-1", "2026-01-01T00:00:00Z", "100");
            read(meter, "r-2", "2026-01-02T00:00:00Z", "115");

            assertThat(readings.readings(meter.id(), ReadingStatus.VALID))
                    .extracting(MeterReading::deviceReadingId).containsExactly("r-1", "r-2", "r-3");
        }

        @Test
        @DisplayName("a value below the previous valid reading is stored, flagged and excluded")
        void belowPrevious() {
            Meter meter = aMeter();
            read(meter, "r-1", "2026-01-01T00:00:00Z", "100");
            MeterReading reset = read(meter, "r-2", "2026-01-02T00:00:00Z", "3").reading();

            assertThat(reset.status()).isEqualTo(ReadingStatus.ANOMALOUS);
            assertThat(reset.anomaly()).isEqualTo(Anomaly.BELOW_PREVIOUS);
            assertThat(readings.readings(meter.id(), ReadingStatus.ANOMALOUS)).containsExactly(reset);
            assertThat(readings.readings(meter.id(), ReadingStatus.VALID)).hasSize(1);
            assertThat(readings.readings(meter.id(), null)).hasSize(2);
        }

        @Test
        @DisplayName("a late reading above the next valid one is flagged ABOVE_NEXT")
        void aboveNext() {
            Meter meter = aMeter();
            read(meter, "r-1", "2026-01-01T00:00:00Z", "100");
            read(meter, "r-3", "2026-01-03T00:00:00Z", "130");
            MeterReading spike = read(meter, "r-2", "2026-01-02T00:00:00Z", "500").reading();

            assertThat(spike.anomaly()).isEqualTo(Anomaly.ABOVE_NEXT);
        }

        @Test
        @DisplayName("a second valid reading at the same instant is flagged, even with the same value")
        void duplicateTimestamp() {
            Meter meter = aMeter();
            read(meter, "r-1", "2026-01-01T00:00:00Z", "100");

            assertThat(read(meter, "r-1b", "2026-01-01T00:00:00Z", "100").reading().anomaly())
                    .isEqualTo(Anomaly.DUPLICATE_TIMESTAMP);
        }

        @Test
        @DisplayName("equal consecutive values are valid: a register can stand still")
        void flatRegister() {
            Meter meter = aMeter();
            read(meter, "r-1", "2026-01-01T00:00:00Z", "100");

            assertThat(read(meter, "r-2", "2026-01-02T00:00:00Z", "100").reading().status()).isEqualTo(ReadingStatus.VALID);
        }

        @Test
        @DisplayName("readings from the future and sub-microsecond instants are refused")
        void refused() {
            Meter meter = aMeter();
            OffsetDateTime tomorrow = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);

            assertThatThrownBy(() -> readings.ingest(meter.id(), new ReadingSubmission("f", tomorrow, dec("1"))))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("future");
            assertThatThrownBy(() -> read(meter, "n", "2026-01-01T00:00:00.000000001Z", "1"))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("microsecond");
            assertThatThrownBy(() -> readings.ingest(UUID.randomUUID(),
                    new ReadingSubmission("x", at("2026-01-01T00:00:00Z"), dec("1"))))
                    .isInstanceOf(MeterNotFoundException.class);
        }

        @Test
        @DisplayName("8 threads delivering a consistent series in random order: every reading valid")
        void concurrentOutOfOrder() throws Exception {
            Meter meter = aMeter();
            List<Callable<IngestionResult>> tasks = new ArrayList<>();
            for (int h = 0; h < 48; h++) {
                int hour = h;
                tasks.add(() -> read(meter, "h-" + hour,
                        Instant.parse("2026-01-01T00:00:00Z").plusSeconds(3600L * hour).toString(),
                        String.valueOf(1000 + hour * 2)));
            }
            Collections.shuffle(tasks, new Random(7));

            List<Object> outcomes = new ArrayList<>();
            for (int chunk = 0; chunk < tasks.size(); chunk += 8) {
                outcomes.addAll(race(tasks.subList(chunk, chunk + 8)));
            }

            assertThat(outcomes).allSatisfy(o -> assertThat(((IngestionResult) o).reading().status())
                    .isEqualTo(ReadingStatus.VALID));
        }
    }

    @Nested
    @DisplayName("batch ingestion")
    class Batch {

        @Test
        @DisplayName("each item has its own outcome, reported in request order")
        void mixedOutcomes() {
            Meter meter = aMeter();
            read(meter, "r-0", "2026-01-01T00:00:00Z", "100");

            BatchResult result = readings.ingestBatch(List.of(
                    new BatchReading(meter.id(), "r-2", at("2026-01-03T00:00:00Z"), dec("140")),
                    new BatchReading(meter.id(), "r-0", at("2026-01-01T00:00:00Z"), dec("100")),
                    new BatchReading(meter.id(), "r-0", at("2026-01-01T00:00:00Z"), dec("999")),
                    new BatchReading(UUID.randomUUID(), "x", at("2026-01-01T00:00:00Z"), dec("1")),
                    new BatchReading(meter.id(), "r-1", at("2026-01-02T00:00:00Z"), dec("120"))));

            assertThat(result.results()).extracting(Item::index).containsExactly(0, 1, 2, 3, 4);
            assertThat(result.results()).extracting(Item::outcome).containsExactly(
                    Outcome.CREATED, Outcome.REPLAYED, Outcome.REJECTED, Outcome.REJECTED, Outcome.CREATED);
            assertThat(result.results().get(2).code()).isEqualTo("IDEMPOTENCY_CONFLICT");
            assertThat(result.results().get(3).code()).isEqualTo("NOT_FOUND");
            assertThat(result.created()).isEqualTo(2);
            assertThat(result.replayed()).isEqualTo(1);
            assertThat(result.rejected()).isEqualTo(2);
        }

        @Test
        @DisplayName("classification does not depend on the order of items in the payload")
        void orderIndependent() {
            Meter inOrder = aMeter();
            Meter shuffled = aMeter();
            String[][] series = {
                    {"a", "2026-01-01T00:00:00Z", "100"}, {"b", "2026-01-02T00:00:00Z", "150"},
                    {"c", "2026-01-03T00:00:00Z", "120"}, {"d", "2026-01-04T00:00:00Z", "160"}};

            List<BatchReading> first = new ArrayList<>();
            List<BatchReading> second = new ArrayList<>();
            for (String[] r : series) {
                first.add(new BatchReading(inOrder.id(), r[0], at(r[1]), dec(r[2])));
                second.addFirst(new BatchReading(shuffled.id(), r[0], at(r[1]), dec(r[2])));
            }
            readings.ingestBatch(first);
            readings.ingestBatch(second);

            assertThat(readings.readings(inOrder.id(), null)).extracting(MeterReading::anomaly)
                    .containsExactly(null, null, Anomaly.BELOW_PREVIOUS, null);
            assertThat(readings.readings(shuffled.id(), null)).extracting(MeterReading::anomaly)
                    .containsExactly(null, null, Anomaly.BELOW_PREVIOUS, null);
        }
    }

    @Nested
    @DisplayName("the database enforces the register, whatever the code does")
    class DatabaseInvariants {

        @Test
        @DisplayName("a direct INSERT of a decreasing VALID reading is refused by the trigger")
        void monotonicTrigger() {
            Meter meter = aMeter();
            read(meter, "r-1", "2026-01-02T00:00:00Z", "100");

            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO meter_readings (meter_id, device_reading_id, read_at, value, status)
                    VALUES (?, 'sneaky', '2026-01-03T00:00:00Z', 50, 'VALID')
                    """, meter.id()))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("meter_readings_monotonic"));
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO meter_readings (meter_id, device_reading_id, read_at, value, status)
                    VALUES (?, 'sneaky', '2026-01-01T00:00:00Z', 150, 'VALID')
                    """, meter.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("meter_readings_monotonic"));
        }

        @Test
        @DisplayName("readings are append-only, and anomalous ones need a reason")
        void appendOnly() {
            Meter meter = aMeter();
            read(meter, "r-1", "2026-01-02T00:00:00Z", "100");

            assertThatThrownBy(() -> jdbc.update("UPDATE meter_readings SET value = 101 WHERE meter_id = ?", meter.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("meter_readings_append_only"));
            assertThatThrownBy(() -> jdbc.update("DELETE FROM meter_readings WHERE meter_id = ?", meter.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("meter_readings_append_only"));
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO meter_readings (meter_id, device_reading_id, read_at, value, status)
                    VALUES (?, 'no-reason', '2026-01-03T00:00:00Z', 1, 'ANOMALOUS')
                    """, meter.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("meter_readings_anomaly_iff_anomalous"));
        }

        @Test
        @DisplayName("a value with more than three decimals is refused, not rounded")
        void noSilentRounding() {
            Meter meter = aMeter();

            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO meter_readings (meter_id, device_reading_id, read_at, value, status)
                    VALUES (?, 'precise', '2026-01-03T00:00:00Z', 1.0005, 'VALID')
                    """, meter.id()))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("register_value_check");
        }
    }

    @Test
    @DisplayName("the readings covering a range are bounded by the nearest valid reading on each side")
    void covering() {
        Meter meter = aMeter();
        read(meter, "a", "2026-01-01T00:00:00Z", "100");
        read(meter, "b", "2026-01-05T00:00:00Z", "140");
        read(meter, "bad", "2026-01-06T00:00:00Z", "1");
        read(meter, "c", "2026-01-10T00:00:00Z", "190");
        read(meter, "d", "2026-01-20T00:00:00Z", "300");
        read(meter, "e", "2026-01-25T00:00:00Z", "350");

        assertThat(readings.validReadingsCovering(meter.id(), Instant.parse("2026-01-03T00:00:00Z"),
                Instant.parse("2026-01-12T00:00:00Z")))
                .extracting(MeterReading::deviceReadingId).containsExactly("a", "b", "c", "d");
        assertThat(readings.validReadingsCovering(meter.id(), Instant.parse("2026-01-05T00:00:00Z"),
                Instant.parse("2026-01-10T00:00:00Z")))
                .extracting(MeterReading::deviceReadingId).containsExactly("b", "c");
    }
}
