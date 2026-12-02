-- Transactional outbox: an event is a row written in the same transaction as the state
-- change it describes, so it exists if and only if that change committed. A relay publishes
-- pending rows afterwards (at least once) and records published_at.
CREATE TABLE outbox_events (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id        uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    event_type      text NOT NULL CHECK (event_type <> ''),
    aggregate_type  text NOT NULL,
    aggregate_id    uuid NOT NULL,
    payload         jsonb NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    attempts        integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    last_error      text,
    published_at    timestamptz
);

-- What the relay scans: pending rows that are due, oldest first.
CREATE INDEX idx_outbox_events_due ON outbox_events (next_attempt_at, id) WHERE published_at IS NULL;
-- What keeps per-aggregate order: "is there an older pending event for this aggregate?"
CREATE INDEX idx_outbox_events_pending_aggregate ON outbox_events (aggregate_id, id) WHERE published_at IS NULL;
