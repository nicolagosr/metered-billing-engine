# ADR 003: Idempotency by natural keys, enforced by the database; overpayment is rejected

**Status:** Accepted

## Context

Every write in this system can be retried: devices resend readings, schedulers rerun billing,
payment providers redeliver callbacks, clients time out and try again. A retry must return the
original result and must never write a second reading, invoice or payment. Retries also race:
the second attempt often starts before the first has committed.

## Decision

Each write has a key that identifies "the same request", the database enforces uniqueness on
it, and a row lock serialises the attempts that would otherwise race past a read-then-write
check.

| Write | Key | Same payload | Different payload | Serialised on | Database backstop |
|---|---|---|---|---|---|
| Reading | `(meter_id, device_reading_id)` | 200, stored reading | 409 `IDEMPOTENCY_CONFLICT` | meter row | `uq_meter_readings_device_reading` |
| Billing run | `(account_id, period)` | 200, existing invoice | 409 `PERIOD_OVERLAPS` if it overlaps another | account row | `invoices_no_overlap` (EXCLUDE … `&&`) |
| Payment | `Idempotency-Key` header | 200, stored payment | 409 `IDEMPOTENCY_CONFLICT` | invoice row | `uq_payments_idempotency_key` |

"Same payload" is compared on values, not bytes: `100.5` and `100.500`, or the same instant
written in two offsets, are the same reading.

The billing key is stronger than uniqueness: an exclusion constraint on
`daterange(period_start, period_end)` refuses any two live invoices of an account whose periods
**overlap**, so January and 15 January – 15 February cannot both be billed. A voided invoice
frees its period.

**Overpayment is rejected, not credited.** A payment larger than the outstanding amount is
`409 OVERPAYMENT` with the outstanding amount in the problem detail, and nothing is written.
Crediting the excess would need a customer-credit liability account, allocation rules for
future invoices, and refunds; none of them are in scope, and rejecting keeps a simple
invariant the database can check: `0 <= amount_paid <= total`. Partial payments are accepted;
the one that reaches the total settles the invoice.

## Consequences

* Concurrency is tested with real threads against PostgreSQL: 16 concurrent deliveries of one
  reading store one row, 16 concurrent billing runs create one invoice, 8 requests with one
  `Idempotency-Key` make one payment, and 10 concurrent payments of 10.00 against 71.19 accept
  exactly 7.
* Only successful payments consume a key. A request refused as an overpayment can be retried
  with the same key and a corrected amount. Providers that expect failures to be replayed too
  would need the refusal stored under the key.
* Locks are per account, meter or invoice; unrelated work never waits.
