-- Double-entry ledger. Every posting is one journal entry with at least two lines whose
-- debits equal its credits, and nothing is ever updated or deleted: a mistake is corrected
-- by a reversing entry. Both rules live here, in the database, so no code path can skip them.
CREATE TABLE journal_entries (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id  uuid NOT NULL REFERENCES accounts (id),
    kind        text NOT NULL CHECK (kind IN ('INVOICE_ISSUED', 'PAYMENT_RECEIVED', 'INVOICE_VOIDED')),
    -- Every posting today is about an invoice; the foreign keys arrive with the invoices
    -- and payments tables (V5, V6).
    invoice_id  uuid NOT NULL,
    payment_id  uuid,
    currency    currency_code NOT NULL,
    description text NOT NULL,
    posted_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT journal_entries_payment_iff_payment_kind CHECK ((kind = 'PAYMENT_RECEIVED') = (payment_id IS NOT NULL))
);
CREATE INDEX idx_journal_entries_account ON journal_entries (account_id, posted_at);

-- Posting twice is impossible, whatever happens upstream.
CREATE UNIQUE INDEX uq_journal_entries_issue ON journal_entries (invoice_id) WHERE kind = 'INVOICE_ISSUED';
CREATE UNIQUE INDEX uq_journal_entries_void ON journal_entries (invoice_id) WHERE kind = 'INVOICE_VOIDED';
CREATE UNIQUE INDEX uq_journal_entries_payment ON journal_entries (payment_id) WHERE payment_id IS NOT NULL;

CREATE TABLE journal_lines (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entry_id       uuid NOT NULL REFERENCES journal_entries (id),
    ledger_account text NOT NULL CHECK (ledger_account IN ('ACCOUNTS_RECEIVABLE', 'REVENUE', 'CASH')),
    side           text NOT NULL CHECK (side IN ('DEBIT', 'CREDIT')),
    amount         money_amount NOT NULL CHECK (amount > 0)
);
CREATE INDEX idx_journal_lines_entry ON journal_lines (entry_id);

-- Balanced entries. A row-level check cannot see an entry whose lines are inserted one by
-- one, so this is a constraint trigger deferred to COMMIT: by then every line of the entry
-- is there, and an unbalanced entry (or one with fewer than two lines) aborts the whole
-- transaction, together with the invoice or payment that caused it.
CREATE FUNCTION assert_journal_entry_balanced() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    entry   uuid;
    lines   integer;
    debits  numeric;
    credits numeric;
BEGIN
    IF TG_TABLE_NAME = 'journal_entries' THEN
        entry := NEW.id;
    ELSE
        entry := NEW.entry_id;
    END IF;

    SELECT count(*),
           coalesce(sum(amount) FILTER (WHERE side = 'DEBIT'), 0),
           coalesce(sum(amount) FILTER (WHERE side = 'CREDIT'), 0)
      INTO lines, debits, credits
      FROM journal_lines
     WHERE entry_id = entry;

    IF lines < 2 OR debits <> credits THEN
        RAISE EXCEPTION 'journal entry % does not balance: % line(s), debits %, credits %',
            entry, lines, debits, credits
            USING ERRCODE = 'check_violation', CONSTRAINT = 'journal_entry_balanced';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER journal_entry_balanced
    AFTER INSERT ON journal_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_journal_entry_balanced();

CREATE CONSTRAINT TRIGGER journal_lines_balanced
    AFTER INSERT ON journal_lines
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_journal_entry_balanced();

CREATE FUNCTION reject_ledger_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'the ledger is append-only; post a reversing entry instead'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'ledger_append_only';
END;
$$;

CREATE TRIGGER journal_entries_append_only BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_change();
CREATE TRIGGER journal_lines_append_only BEFORE UPDATE OR DELETE ON journal_lines
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_change();
