CREATE EXTENSION IF NOT EXISTS btree_gist;

-- An invoice is in its account's currency (composite FK, as for accounts and tariffs).
ALTER TABLE accounts ADD CONSTRAINT uq_accounts_id_currency UNIQUE (id, currency);

CREATE TABLE invoices (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id   uuid NOT NULL,
    -- [period_start, period_end) in the tariff's local calendar.
    period_start date NOT NULL,
    period_end   date NOT NULL,
    status       text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'ISSUED', 'PAID', 'VOID')),
    currency     currency_code NOT NULL,
    total        money_amount NOT NULL CHECK (total >= 0),
    amount_paid  money_amount NOT NULL DEFAULT 0,
    created_at   timestamptz NOT NULL DEFAULT now(),
    issued_at    timestamptz,
    paid_at      timestamptz,
    voided_at    timestamptz,
    FOREIGN KEY (account_id, currency) REFERENCES accounts (id, currency),
    CONSTRAINT invoices_period_not_empty CHECK (period_start < period_end),
    -- Overpayment is impossible, not merely unlikely.
    CONSTRAINT invoices_paid_within_total CHECK (amount_paid >= 0 AND amount_paid <= total),
    CONSTRAINT invoices_payments_only_when_issued CHECK (amount_paid = 0 OR status IN ('ISSUED', 'PAID')),
    CONSTRAINT invoices_paid_iff_settled CHECK ((status = 'PAID') = (total > 0 AND amount_paid = total)),
    CONSTRAINT invoices_issued_at CHECK ((status NOT IN ('ISSUED', 'PAID') OR issued_at IS NOT NULL)
                                         AND (status <> 'DRAFT' OR issued_at IS NULL)),
    -- One invoice per account and period: no two live invoices of an account may even
    -- overlap. Exact duplicates are the special case; a voided invoice frees its period.
    CONSTRAINT invoices_no_overlap EXCLUDE USING gist (
        account_id WITH =,
        daterange(period_start, period_end) WITH &&
    ) WHERE (status <> 'VOID')
);
CREATE INDEX idx_invoices_account ON invoices (account_id, period_start);

CREATE TABLE invoice_lines (
    invoice_id        uuid NOT NULL REFERENCES invoices (id),
    position          smallint NOT NULL CHECK (position >= 1),
    kind              text NOT NULL CHECK (kind IN ('ENERGY', 'STANDING_CHARGE')),
    description       text NOT NULL,
    tariff_version_id uuid NOT NULL REFERENCES tariff_versions (id),
    -- The time-of-use band or tier the energy was priced in; null for standing charges.
    band              text,
    segment_start     date NOT NULL,
    segment_end       date NOT NULL CHECK (segment_start < segment_end),
    quantity          numeric NOT NULL CHECK (quantity >= 0 AND scale(quantity) <= 6),
    unit              text NOT NULL CHECK (unit IN ('kWh', 'day')),
    unit_price        unit_price NOT NULL,
    -- Rounded HALF_EVEN to the currency's minor unit, once, here (ADR 001).
    amount            money_amount NOT NULL CHECK (amount >= 0),
    PRIMARY KEY (invoice_id, position)
);

-- The total of an invoice is the sum of its rounded lines, never a separately rounded sum.
-- Deferred to COMMIT so the invoice row and its lines can be written in any order.
CREATE FUNCTION assert_invoice_total() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    invoice uuid;
    expected numeric;
    lines_sum numeric;
BEGIN
    IF TG_TABLE_NAME = 'invoices' THEN
        invoice := NEW.id;
    ELSE
        invoice := NEW.invoice_id;
    END IF;
    SELECT total INTO expected FROM invoices WHERE id = invoice;
    SELECT coalesce(sum(amount), 0) INTO lines_sum FROM invoice_lines WHERE invoice_id = invoice;
    IF expected <> lines_sum THEN
        RAISE EXCEPTION 'invoice % total % is not the sum of its lines %', invoice, expected, lines_sum
            USING ERRCODE = 'check_violation', CONSTRAINT = 'invoice_total_is_sum_of_lines';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER invoice_total_is_sum_of_lines
    AFTER INSERT OR UPDATE ON invoices
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_invoice_total();

CREATE CONSTRAINT TRIGGER invoice_lines_sum_to_total
    AFTER INSERT ON invoice_lines
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_invoice_total();

-- The state machine, and immutability, in the database:
--   DRAFT -> ISSUED | VOID,  ISSUED -> PAID | VOID,  PAID and VOID are final.
-- What was billed (account, period, currency, total) never changes; only the status, the
-- amount paid and their timestamps move.
CREATE FUNCTION guard_invoice_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.account_id IS DISTINCT FROM OLD.account_id
       OR NEW.period_start IS DISTINCT FROM OLD.period_start
       OR NEW.period_end IS DISTINCT FROM OLD.period_end
       OR NEW.currency IS DISTINCT FROM OLD.currency
       OR NEW.total IS DISTINCT FROM OLD.total
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'invoice % is immutable: only its status and payments may change', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'invoices_immutable';
    END IF;
    IF OLD.status IN ('PAID', 'VOID') THEN
        RAISE EXCEPTION 'invoice % is % and final', OLD.id, OLD.status
            USING ERRCODE = 'check_violation', CONSTRAINT = 'invoice_transition';
    END IF;
    IF NEW.status <> OLD.status AND NOT (
           (OLD.status = 'DRAFT' AND NEW.status IN ('ISSUED', 'VOID'))
        OR (OLD.status = 'ISSUED' AND NEW.status IN ('PAID', 'VOID'))) THEN
        RAISE EXCEPTION 'invoice % cannot go from % to %', OLD.id, OLD.status, NEW.status
            USING ERRCODE = 'check_violation', CONSTRAINT = 'invoice_transition';
    END IF;
    IF NEW.amount_paid < OLD.amount_paid THEN
        RAISE EXCEPTION 'amount paid on invoice % cannot decrease', OLD.id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'invoices_immutable';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER invoices_guard BEFORE UPDATE ON invoices
    FOR EACH ROW EXECUTE FUNCTION guard_invoice_update();

CREATE FUNCTION reject_invoice_delete() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'invoices are never deleted; void them'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'invoices_immutable';
END;
$$;

CREATE TRIGGER invoices_no_delete BEFORE DELETE ON invoices
    FOR EACH ROW EXECUTE FUNCTION reject_invoice_delete();

-- Lines are written with their draft and never touched again.
CREATE FUNCTION guard_invoice_lines() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' AND (SELECT status FROM invoices WHERE id = NEW.invoice_id) = 'DRAFT' THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'invoice lines are frozen once written, and cannot be added after issue'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'invoice_lines_frozen';
END;
$$;

CREATE TRIGGER invoice_lines_guard BEFORE INSERT OR UPDATE OR DELETE ON invoice_lines
    FOR EACH ROW EXECUTE FUNCTION guard_invoice_lines();

-- A tariff version may not start inside a period already invoiced to an account on that
-- tariff: the invoice would no longer be explained by the versions in force. Billing reads
-- the tariff under FOR SHARE and adding a version takes FOR UPDATE, so the two serialise.
CREATE FUNCTION guard_tariff_version_history() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM invoices i JOIN accounts a ON a.id = i.account_id
                WHERE a.tariff_id = NEW.tariff_id
                  AND i.status <> 'VOID'
                  AND i.period_end > NEW.effective_from) THEN
        RAISE EXCEPTION 'tariff % already has invoices for periods after %', NEW.tariff_id, NEW.effective_from
            USING ERRCODE = 'check_violation', CONSTRAINT = 'tariff_version_after_invoiced_periods';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER tariff_version_after_invoiced_periods BEFORE INSERT ON tariff_versions
    FOR EACH ROW EXECUTE FUNCTION guard_tariff_version_history();

ALTER TABLE journal_entries
    ADD CONSTRAINT fk_journal_entries_invoice FOREIGN KEY (invoice_id) REFERENCES invoices (id);
