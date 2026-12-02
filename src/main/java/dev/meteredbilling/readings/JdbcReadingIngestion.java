package dev.meteredbilling.readings;

import static dev.meteredbilling.shared.Timestamps.utc;

import dev.meteredbilling.accounts.MeterNotFoundException;
import dev.meteredbilling.readings.BatchResult.Item;
import dev.meteredbilling.readings.BatchResult.Outcome;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.IdempotencyConflictException;
import dev.meteredbilling.shared.NotFoundException;
import dev.meteredbilling.shared.Timestamps;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class JdbcReadingIngestion implements ReadingIngestion {

    /** Device clocks drift; a reading further ahead than this is a broken clock, not a reading. */
    static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    private static final String COLUMNS =
            "id, meter_id, device_reading_id, read_at, value, status, anomaly, received_at";

    private static final RowMapper<MeterReading> MAPPER = (rs, n) -> new MeterReading(
            rs.getObject("id", UUID.class),
            rs.getObject("meter_id", UUID.class),
            rs.getString("device_reading_id"),
            Timestamps.instant(rs, "read_at"),
            rs.getBigDecimal("value"),
            ReadingStatus.valueOf(rs.getString("status")),
            rs.getString("anomaly") == null ? null : Anomaly.valueOf(rs.getString("anomaly")),
            Timestamps.instant(rs, "received_at"));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    JdbcReadingIngestion(JdbcTemplate jdbc, PlatformTransactionManager transactions, Clock clock) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    @Override
    public IngestionResult ingest(UUID meterId, ReadingSubmission submission) {
        validate(submission);
        return tx.execute(status -> ingestLocked(meterId, submission));
    }

    private IngestionResult ingestLocked(UUID meterId, ReadingSubmission submission) {
        // Every reading of a meter is classified against the others, so ingestion for one
        // meter is serialised. Different meters never wait for each other.
        if (jdbc.queryForList("SELECT id FROM meters WHERE id = ? FOR NO KEY UPDATE", UUID.class, meterId).isEmpty()) {
            throw new MeterNotFoundException(meterId);
        }

        List<MeterReading> existing = jdbc.query(
                "SELECT " + COLUMNS + " FROM meter_readings WHERE meter_id = ? AND device_reading_id = ?",
                MAPPER, meterId, submission.deviceReadingId());
        if (!existing.isEmpty()) {
            MeterReading stored = existing.getFirst();
            if (!stored.samePayloadAs(submission)) {
                throw new IdempotencyConflictException("device reading id", submission.deviceReadingId());
            }
            return new IngestionResult(stored, true);
        }

        Anomaly anomaly = classify(meterId, submission.readAt().toInstant(), submission.value());
        MeterReading stored = jdbc.queryForObject("""
                INSERT INTO meter_readings (meter_id, device_reading_id, read_at, value, status, anomaly)
                VALUES (?, ?, ?, ?, ?, ?)
                RETURNING\s""" + COLUMNS,
                MAPPER, meterId, submission.deviceReadingId(), submission.readAt(), submission.value(),
                anomaly == null ? ReadingStatus.VALID.name() : ReadingStatus.ANOMALOUS.name(),
                anomaly == null ? null : anomaly.name());
        return new IngestionResult(stored, false);
    }

    /**
     * Compares the reading with its nearest valid neighbours in time. The valid series is
     * non-decreasing, so the two neighbours are the only readings that can contradict it.
     */
    private Anomaly classify(UUID meterId, Instant readAt, BigDecimal value) {
        record Neighbours(BigDecimal previous, BigDecimal next, boolean sameInstant) {
        }
        Neighbours n = jdbc.queryForObject("""
                SELECT (SELECT value FROM meter_readings
                         WHERE meter_id = ? AND status = 'VALID' AND read_at < ?
                         ORDER BY read_at DESC LIMIT 1) AS previous,
                       (SELECT value FROM meter_readings
                         WHERE meter_id = ? AND status = 'VALID' AND read_at > ?
                         ORDER BY read_at LIMIT 1) AS next,
                       EXISTS (SELECT 1 FROM meter_readings
                                WHERE meter_id = ? AND status = 'VALID' AND read_at = ?) AS same_instant
                """, (rs, i) -> new Neighbours(rs.getBigDecimal("previous"), rs.getBigDecimal("next"),
                        rs.getBoolean("same_instant")),
                meterId, utc(readAt), meterId, utc(readAt), meterId, utc(readAt));
        if (n.sameInstant()) {
            return Anomaly.DUPLICATE_TIMESTAMP;
        }
        if (n.previous() != null && value.compareTo(n.previous()) < 0) {
            return Anomaly.BELOW_PREVIOUS;
        }
        if (n.next() != null && value.compareTo(n.next()) > 0) {
            return Anomaly.ABOVE_NEXT;
        }
        return null;
    }

    private void validate(ReadingSubmission submission) {
        Instant readAt = submission.readAt().toInstant();
        if (readAt.getNano() % 1_000 != 0) {
            // PostgreSQL keeps microseconds. Truncating would make an exact replay look different.
            throw new IllegalArgumentException("readAt has more than microsecond precision");
        }
        if (readAt.isAfter(clock.instant().plus(MAX_CLOCK_SKEW))) {
            throw new IllegalArgumentException("readAt " + readAt + " is in the future");
        }
    }

    @Override
    public BatchResult ingestBatch(List<BatchReading> readings) {
        Integer[] order = new Integer[readings.size()];
        Arrays.setAll(order, i -> i);
        Arrays.sort(order, Comparator.<Integer, UUID>comparing(i -> readings.get(i).meterId())
                .thenComparing(i -> readings.get(i).readAt().toInstant())
                .thenComparing(i -> i));

        Item[] items = new Item[readings.size()];
        for (int index : order) {
            BatchReading reading = readings.get(index);
            try {
                IngestionResult result = ingest(reading.meterId(), reading.submission());
                items[index] = new Item(index, result.replayed() ? Outcome.REPLAYED : Outcome.CREATED,
                        result.reading(), null, null);
            } catch (ConflictException e) {
                items[index] = new Item(index, Outcome.REJECTED, null, e.code(), e.getMessage());
            } catch (NotFoundException e) {
                items[index] = new Item(index, Outcome.REJECTED, null, "NOT_FOUND", e.getMessage());
            } catch (IllegalArgumentException e) {
                items[index] = new Item(index, Outcome.REJECTED, null, "INVALID", e.getMessage());
            }
        }
        return BatchResult.of(new ArrayList<>(Arrays.asList(items)));
    }

    @Override
    public List<MeterReading> readings(UUID meterId, ReadingStatus status) {
        requireMeter(meterId);
        return jdbc.query("SELECT " + COLUMNS + " FROM meter_readings WHERE meter_id = ?"
                        + " AND (?::text IS NULL OR status = ?) ORDER BY read_at, received_at",
                MAPPER, meterId, status == null ? null : status.name(), status == null ? null : status.name());
    }

    @Override
    public List<MeterReading> validReadingsCovering(UUID meterId, Instant from, Instant to) {
        requireMeter(meterId);
        return jdbc.query("""
                (SELECT %1$s FROM meter_readings
                  WHERE meter_id = ? AND status = 'VALID' AND read_at <= ?
                  ORDER BY read_at DESC LIMIT 1)
                UNION ALL
                (SELECT %1$s FROM meter_readings
                  WHERE meter_id = ? AND status = 'VALID' AND read_at > ? AND read_at < ?)
                UNION ALL
                (SELECT %1$s FROM meter_readings
                  WHERE meter_id = ? AND status = 'VALID' AND read_at >= ? AND read_at > ?
                  ORDER BY read_at LIMIT 1)
                ORDER BY read_at
                """.formatted(COLUMNS), MAPPER,
                meterId, utc(from),
                meterId, utc(from), utc(to),
                meterId, utc(to), utc(from));
    }

    private void requireMeter(UUID meterId) {
        if (jdbc.queryForList("SELECT id FROM meters WHERE id = ?", UUID.class, meterId).isEmpty()) {
            throw new MeterNotFoundException(meterId);
        }
    }
}
