# ADR 004: Double-entry invariants live in the database

**Status:** Accepted

## Context

A ledger is only useful if it is always balanced and never rewritten. Checking that in Java
protects one code path; a migration script, a hot-fix in `psql`, or a future service writing to
the same tables would bypass it. Balance is also a property of a whole entry, while lines are
inserted one at a time, so a row-level `CHECK` cannot express it.

## Decision

* Postings are journal entries with lines on `ACCOUNTS_RECEIVABLE`, `REVENUE` and `CASH`, each
  tagged with the customer account. `PostingRules` is the only code that chooses a debit or a
  credit: issue = DR receivable / CR revenue, payment = DR cash / CR receivable, void = the exact
  reverse of issue.
* **Balanced entries**: a `CONSTRAINT TRIGGER … DEFERRABLE INITIALLY DEFERRED` on both tables
  checks at `COMMIT` that every touched entry has at least two lines and equal debits and
  credits. An unbalanced entry rolls back the whole transaction, including the invoice or
  payment that caused it.
* **Append-only**: `UPDATE` and `DELETE` on entries and lines raise. Corrections are reversing
  entries.
* **No double posting**: partial unique indexes allow one `INVOICE_ISSUED` and one
  `INVOICE_VOIDED` entry per invoice, and one entry per payment.
* **Postings require a transaction**: `Ledger` methods are `Propagation.MANDATORY`, so an entry
  can only be written as part of the business change it records.
* The same style protects the rest of the money path: the invoice total equals the sum of its
  lines, `amount_paid` equals the sum of the payments (both deferred), `amount_paid <= total`,
  the invoice state machine and immutability are a `BEFORE UPDATE` trigger, and every database
  rule raises with a constraint name, so the API reports which rule a write broke.
* Balances are **derived** from the ledger (`GET /accounts/{id}/balance`), never stored.

## Consequences

* `LedgerIT` writes unbalanced, one-line and late-added lines with plain SQL and shows the
  commit failing; `LedgerProperties` drives the posting rules with random sequences;
  `LedgerStormIT` runs 400 concurrent operations through the services and checks that the
  trial balance is zero and receivable equals what is outstanding, per account.
* The deferred checks run once per inserted row at commit. That is a handful of indexed sums
  per posting here; a ledger with thousands of lines per entry would want a statement-level
  check instead.
* Tests clean up with `TRUNCATE`, which row triggers do not see. Production code never
  truncates.
