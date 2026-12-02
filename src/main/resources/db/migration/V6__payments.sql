ALTER TABLE invoices ADD CONSTRAINT uq_invoices_id_currency UNIQUE (id, currency);

-- A payment against one invoice. The idempotency key is the client's: a retried request with
-- the same key must not pay twice, so the key is unique across all payments.
CREATE TABLE payments (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    invoice_id      uuid NOT NULL,
    idempotency_key text NOT NULL CHECK (length(idempotency_key) BETWEEN 1 AND 255),
    amount          money_amount NOT NULL CHECK (amount > 0),
    currency        currency_code NOT NULL,
    received_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_payments_idempotency_key UNIQUE (idempotency_key),
    FOREIGN KEY (invoice_id, currency) REFERENCES invoices (id, currency)
);
CREATE INDEX idx_payments_invoice ON payments (invoice_id);

CREATE FUNCTION reject_payment_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'payments are append-only'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'payments_append_only';
END;
$$;

CREATE TRIGGER payments_append_only BEFORE UPDATE OR DELETE ON payments
    FOR EACH ROW EXECUTE FUNCTION reject_payment_change();

-- What an invoice says was paid is exactly what its payments add up to. Deferred, because
-- the payment row and the invoice's amount_paid are written by two statements.
CREATE FUNCTION assert_amount_paid() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    invoice  uuid;
    recorded numeric;
    received numeric;
BEGIN
    IF TG_TABLE_NAME = 'invoices' THEN
        invoice := NEW.id;
    ELSE
        invoice := NEW.invoice_id;
    END IF;
    SELECT amount_paid INTO recorded FROM invoices WHERE id = invoice;
    SELECT coalesce(sum(amount), 0) INTO received FROM payments WHERE invoice_id = invoice;
    IF recorded <> received THEN
        RAISE EXCEPTION 'invoice % records % paid but its payments add up to %', invoice, recorded, received
            USING ERRCODE = 'check_violation', CONSTRAINT = 'invoice_amount_paid_is_sum_of_payments';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER invoice_amount_paid_is_sum_of_payments
    AFTER INSERT OR UPDATE ON invoices
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_amount_paid();

CREATE CONSTRAINT TRIGGER payments_sum_to_amount_paid
    AFTER INSERT ON payments
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION assert_amount_paid();

ALTER TABLE journal_entries
    ADD CONSTRAINT fk_journal_entries_payment FOREIGN KEY (payment_id) REFERENCES payments (id);
