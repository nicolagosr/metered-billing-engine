-- An account is billed in its tariff's currency. The composite foreign key makes that a
-- database fact rather than something each INSERT has to remember.
ALTER TABLE tariffs ADD CONSTRAINT uq_tariffs_id_currency UNIQUE (id, currency);

CREATE TABLE accounts (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    name       text NOT NULL,
    tariff_id  uuid NOT NULL,
    currency   currency_code NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tariff_id, currency) REFERENCES tariffs (id, currency)
);
CREATE INDEX idx_accounts_tariff ON accounts (tariff_id);

CREATE TABLE meters (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id    uuid NOT NULL REFERENCES accounts (id),
    serial_number text NOT NULL UNIQUE,
    unit          text NOT NULL DEFAULT 'kWh' CHECK (unit = 'kWh'),
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_meters_account ON meters (account_id);

-- A cumulative register: kWh to the watt-hour.
CREATE DOMAIN register_value AS numeric
    CHECK (VALUE >= 0 AND scale(VALUE) <= 3);

-- Readings are evidence. Every one is stored, including the ones that make no sense:
-- an ANOMALOUS reading is kept with its reason and excluded from consumption.
CREATE TABLE meter_readings (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    meter_id          uuid NOT NULL REFERENCES meters (id),
    device_reading_id text NOT NULL CHECK (length(device_reading_id) BETWEEN 1 AND 128),
    read_at           timestamptz NOT NULL,
    value             register_value NOT NULL,
    status            text NOT NULL CHECK (status IN ('VALID', 'ANOMALOUS')),
    anomaly           text CHECK (anomaly IN ('BELOW_PREVIOUS', 'ABOVE_NEXT', 'DUPLICATE_TIMESTAMP')),
    received_at       timestamptz NOT NULL DEFAULT clock_timestamp(),
    -- The idempotency key of ingestion: a device never reuses an id for another reading.
    CONSTRAINT uq_meter_readings_device_reading UNIQUE (meter_id, device_reading_id),
    CONSTRAINT meter_readings_anomaly_iff_anomalous CHECK ((status = 'VALID') = (anomaly IS NULL))
);

-- At most one valid reading per instant; also the index every consumption query walks.
CREATE UNIQUE INDEX uq_meter_readings_valid_instant
    ON meter_readings (meter_id, read_at) INCLUDE (value) WHERE status = 'VALID';

-- The valid readings of a meter never decrease over time. The service classifies readings
-- under a lock on the meter; this trigger is the backstop, and takes the same lock itself so
-- that it holds even for writers that bypass the service. Under READ COMMITTED each query
-- below runs with a fresh snapshot taken after the lock is granted, so it sees every reading
-- committed by the writer it waited for.
CREATE FUNCTION check_register_monotonic() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    previous_value numeric;
    next_value     numeric;
BEGIN
    PERFORM 1 FROM meters WHERE id = NEW.meter_id FOR NO KEY UPDATE;

    SELECT value INTO previous_value FROM meter_readings
     WHERE meter_id = NEW.meter_id AND status = 'VALID' AND read_at < NEW.read_at
     ORDER BY read_at DESC LIMIT 1;
    SELECT value INTO next_value FROM meter_readings
     WHERE meter_id = NEW.meter_id AND status = 'VALID' AND read_at > NEW.read_at
     ORDER BY read_at LIMIT 1;

    IF previous_value > NEW.value OR next_value < NEW.value THEN
        RAISE EXCEPTION 'valid reading % at % breaks the monotonic register of meter %',
            NEW.value, NEW.read_at, NEW.meter_id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'meter_readings_monotonic';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER meter_readings_monotonic BEFORE INSERT ON meter_readings
    FOR EACH ROW WHEN (NEW.status = 'VALID') EXECUTE FUNCTION check_register_monotonic();

CREATE FUNCTION reject_reading_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'meter readings are append-only'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'meter_readings_append_only';
END;
$$;

CREATE TRIGGER meter_readings_append_only BEFORE UPDATE OR DELETE ON meter_readings
    FOR EACH ROW EXECUTE FUNCTION reject_reading_change();
