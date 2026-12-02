-- Numeric domains. Columns are unconstrained `numeric` plus a CHECK on scale(), never
-- numeric(p,s): numeric(12,6) silently rounds 0.1234567 to 0.123457 on INSERT, and silent
-- rounding is exactly what a billing system must not do. An over-precise value is rejected.
CREATE DOMAIN unit_price AS numeric
    CHECK (VALUE >= 0 AND scale(VALUE) <= 6 AND VALUE < 1000000);

CREATE DOMAIN kwh AS numeric
    CHECK (VALUE >= 0 AND scale(VALUE) <= 6);

CREATE DOMAIN money_amount AS numeric
    CHECK (scale(VALUE) <= 4);

CREATE DOMAIN currency_code AS char(3)
    CHECK (VALUE ~ '^[A-Z]{3}$');

CREATE TABLE tariffs (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code       text NOT NULL UNIQUE,
    name       text NOT NULL,
    currency   currency_code NOT NULL,
    time_zone  text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE tariff_versions (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tariff_id               uuid NOT NULL REFERENCES tariffs (id),
    effective_from          date NOT NULL,
    standing_charge_per_day unit_price NOT NULL,
    pricing_model           text NOT NULL CHECK (pricing_model IN ('TIERED', 'TIME_OF_USE')),
    created_at              timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_tariff_versions_effective_from UNIQUE (tariff_id, effective_from)
);

-- Tier `position` n covers (upper bound of n-1, up_to_kwh]; the last tier has no bound.
CREATE TABLE tariff_tiers (
    version_id uuid NOT NULL REFERENCES tariff_versions (id),
    position   smallint NOT NULL CHECK (position >= 1),
    up_to_kwh  kwh CHECK (up_to_kwh > 0),
    unit_price unit_price NOT NULL,
    PRIMARY KEY (version_id, position)
);

CREATE TABLE tariff_tou_bands (
    version_id uuid NOT NULL REFERENCES tariff_versions (id),
    band       text NOT NULL,
    position   smallint NOT NULL CHECK (position >= 1),
    unit_price unit_price NOT NULL,
    PRIMARY KEY (version_id, band),
    UNIQUE (version_id, position)
);

-- Local wall-clock windows [starts_at, ends_at); ends_at <= starts_at runs past midnight.
CREATE TABLE tariff_tou_windows (
    version_id uuid NOT NULL,
    band       text NOT NULL,
    starts_at  time NOT NULL,
    ends_at    time NOT NULL CHECK (ends_at <> starts_at),
    PRIMARY KEY (version_id, band, starts_at),
    FOREIGN KEY (version_id, band) REFERENCES tariff_tou_bands (version_id, band)
);

-- A version is a contract: once written it never changes. A correction is a new version.
CREATE FUNCTION reject_tariff_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'tariff versions are immutable; add a new version instead'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'tariff_versions_immutable';
END;
$$;

CREATE TRIGGER tariff_versions_immutable BEFORE UPDATE OR DELETE ON tariff_versions
    FOR EACH ROW EXECUTE FUNCTION reject_tariff_change();
CREATE TRIGGER tariff_tiers_immutable BEFORE UPDATE OR DELETE ON tariff_tiers
    FOR EACH ROW EXECUTE FUNCTION reject_tariff_change();
CREATE TRIGGER tariff_tou_bands_immutable BEFORE UPDATE OR DELETE ON tariff_tou_bands
    FOR EACH ROW EXECUTE FUNCTION reject_tariff_change();
CREATE TRIGGER tariff_tou_windows_immutable BEFORE UPDATE OR DELETE ON tariff_tou_windows
    FOR EACH ROW EXECUTE FUNCTION reject_tariff_change();
