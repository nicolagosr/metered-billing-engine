package dev.meteredbilling.outbox;

import dev.meteredbilling.shared.Timestamps;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class JdbcOutbox implements Outbox {

    static final String COLUMNS = """
            id, event_id, event_type, aggregate_type, aggregate_id, payload::text AS payload, created_at,
            attempts, next_attempt_at, last_error, published_at""";

    static final RowMapper<OutboxEvent> MAPPER = (rs, n) -> new OutboxEvent(
            rs.getLong("id"), rs.getObject("event_id", UUID.class), rs.getString("event_type"),
            rs.getString("aggregate_type"), rs.getObject("aggregate_id", UUID.class), rs.getString("payload"),
            Timestamps.instant(rs, "created_at"), rs.getInt("attempts"), Timestamps.instant(rs, "next_attempt_at"),
            rs.getString("last_error"), Timestamps.instant(rs, "published_at"));

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    JdbcOutbox(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String eventType, String aggregateType, UUID aggregateId, Object payload) {
        jdbc.update("""
                INSERT INTO outbox_events (event_type, aggregate_type, aggregate_id, payload)
                VALUES (?, ?, ?, ?::jsonb)
                """, eventType, aggregateType, aggregateId, json.writeValueAsString(payload));
    }

    @Override
    @Transactional(readOnly = true)
    public List<OutboxEvent> events(UUID aggregateId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox_events WHERE aggregate_id = ? ORDER BY id",
                MAPPER, aggregateId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OutboxEvent> recent(int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox_events ORDER BY id DESC LIMIT ?", MAPPER, limit);
    }
}
