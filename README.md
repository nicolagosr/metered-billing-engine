# metered-billing-engine

Usage-based billing for metered utilities (electricity in kWh), built on PostgreSQL 17,
Java 21 and Spring Boot 4.2.

Meters send cumulative register readings. The engine ingests them idempotently, flags the ones
that make no sense, turns them into consumption for any period, prices it with versioned
tariffs (tiered blocks, time-of-use bands in a local time zone, a daily standing charge),
issues invoices, takes payments, and records every money movement in a double-entry ledger,
with events published through a transactional outbox.

The arithmetic is the easy part. Most of the code is about keeping it **correct**: a single
rounding point, consumption that is additive by construction, invariants that the database
enforces whichever code path writes, and idempotency that holds under real concurrency. Each
of those claims has a test that would fail if it stopped being true;
[how correctness is enforced](#how-correctness-is-enforced) maps them one by one.

```
docker compose up --build   # PostgreSQL 17 + API on :8080, schema migrated by Flyway
./mvnw verify               # 183 tests: unit, jqwik properties, and integration tests on a real PostgreSQL
```

---

## Contents

- [Quick start](#quick-start)
- [Walkthrough](#walkthrough)
- [Architecture](#architecture)
- [The billing model](#the-billing-model)
- [How correctness is enforced](#how-correctness-is-enforced)
- [Testing](#testing)
- [Configuration](#configuration)
- [Limitations](#limitations)
- [Architecture Decision Records](#architecture-decision-records)

---

## Quick start

Requirements: Docker. Java 21 only to run the tests or the app outside Docker.

```bash
docker compose up --build
# Ports are overridable if 5432/8080 are taken:
POSTGRES_PORT=5434 APP_PORT=8088 docker compose up --build
```

OpenAPI: `http://localhost:8080/v3/api-docs`, Swagger UI: `http://localhost:8080/swagger-ui.html`,
health: `http://localhost:8080/actuator/health`.

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/v1/tariffs` | Create a tariff with its first version |
| `POST` | `/api/v1/tariffs/{id}/versions` | Append a version (append-only, immutable) |
| `POST` | `/api/v1/accounts` | Open an account on a tariff |
| `POST` | `/api/v1/accounts/{id}/meters` | Add a meter |
| `POST` | `/api/v1/meters/{id}/readings` | Ingest one reading: 201, 200 on replay, 409 on conflict |
| `POST` | `/api/v1/readings/batch` | Ingest up to 1,000 readings, per-item outcomes |
| `GET` | `/api/v1/meters/{id}/readings?status=ANOMALOUS` | Stored readings, optionally by status |
| `GET` | `/api/v1/meters/{id}/consumption?from=…&to=…` | Pro-rated consumption over `[from, to)` |
| `POST` | `/api/v1/accounts/{id}/invoices` | Billing run for a period: 201, or 200 with the existing invoice |
| `GET` | `/api/v1/invoices/{id}` | Invoice with its lines |
| `POST` | `/api/v1/invoices/{id}/issue` | DRAFT → ISSUED (posts to the ledger, writes `invoice.issued`) |
| `POST` | `/api/v1/invoices/{id}/void` | DRAFT or ISSUED → VOID |
| `POST` | `/api/v1/invoices/{id}/payments` | Payment, with a required `Idempotency-Key` header |
| `GET` | `/api/v1/accounts/{id}/balance` | Receivable, revenue and cash, derived from the ledger |
| `GET` | `/api/v1/accounts/{id}/journal` | The account's journal entries |
| `GET` | `/api/v1/ledger/trial-balance` | Debits and credits per currency |
| `GET` | `/api/v1/outbox/events` | Recent outbox events and their delivery state |

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details
(`application/problem+json`). A 409 carries a stable `code` (`IDEMPOTENCY_CONFLICT`,
`READINGS_INCOMPLETE`, `PERIOD_OVERLAPS`, `ILLEGAL_TRANSITION`, `OVERPAYMENT`, …) and, where it
helps, the data to act on, such as the outstanding amount. Every decimal in JSON is a string
(`"71.19"`), because a JSON number is a double in most clients.

---

## Walkthrough

Run against a fresh `docker compose up --build`, with `curl` and `jq`. The outputs below are
copied from that run; only generated ids differ between runs, and none are shown.

<!-- walkthrough:start -->

**1. A tariff.** The first 100 kWh of a period at 0.28 EUR, the rest at 0.34, plus 0.45 EUR a
day. From 15 February it changes to time-of-use: 0.38 from 07:00 to 22:00 Berlin time, 0.22
overnight, 0.50 a day.

```bash
API=http://localhost:8080/api/v1
JSON='Content-Type: application/json'

TARIFF=$(curl -s -X POST $API/tariffs -H "$JSON" -d '{
  "code": "HOME-2026", "name": "Home electricity", "currency": "EUR", "timeZone": "Europe/Berlin",
  "version": {
    "effectiveFrom": "2026-01-01", "standingChargePerDay": "0.45",
    "energy": {"model": "TIERED", "tiers": [{"upToKwh": "100", "unitPrice": "0.28"}, {"unitPrice": "0.34"}]}
  }
}' | jq -r .id)

curl -s -X POST $API/tariffs/$TARIFF/versions -H "$JSON" -d '{
  "effectiveFrom": "2026-02-15", "standingChargePerDay": "0.50",
  "energy": {"model": "TIME_OF_USE", "bands": [
    {"name": "PEAK",     "unitPrice": "0.38", "windows": [{"from": "07:00", "to": "22:00"}]},
    {"name": "OFF_PEAK", "unitPrice": "0.22", "windows": [{"from": "22:00", "to": "07:00"}]}
  ]}
}' | jq -c '[.versions[] | {effectiveFrom, model: .energy.model}]'
```
```text
[{"effectiveFrom":"2026-01-01","model":"TIERED"},{"effectiveFrom":"2026-02-15","model":"TIME_OF_USE"}]
```

**2. An account on that tariff, with one meter.**

```bash
ACCOUNT=$(curl -s -X POST $API/accounts -H "$JSON" \
  -d "{\"name\": \"Flat 3B\", \"tariffId\": \"$TARIFF\"}" | jq -r .id)
METER=$(curl -s -X POST $API/accounts/$ACCOUNT/meters -H "$JSON" \
  -d '{"serialNumber": "SN-0001"}' | jq -r .id)
```

**3. A reading, its replay, and a conflicting reuse of its id.** The device resends the same
reading: 200 with the stored one. Same id, different value: 409.

```bash
READING='{"deviceReadingId": "r-0", "readAt": "2026-01-01T00:00:00+01:00", "value": "1000"}'
curl -s -o /dev/null -w '%{http_code}\n' -X POST $API/meters/$METER/readings -H "$JSON" -d "$READING"
curl -s -o /dev/null -w '%{http_code}\n' -X POST $API/meters/$METER/readings -H "$JSON" -d "$READING"
curl -s -X POST $API/meters/$METER/readings -H "$JSON" \
  -d '{"deviceReadingId": "r-0", "readAt": "2026-01-01T00:00:00+01:00", "value": "1001"}' | jq -c '{status, code}'
```
```text
201
200
{"status":409,"code":"IDEMPOTENCY_CONFLICT"}
```

**4. A batch, out of order, with a register reset in it.** The batch is applied per meter in
time order, so the order of the payload does not matter. The value 7 on 10 February is below
the 1 186 of 1 February: stored, flagged, and kept out of consumption.

```bash
curl -s -X POST $API/readings/batch -H "$JSON" -d "{\"readings\": [
  {\"meterId\": \"$METER\", \"deviceReadingId\": \"r-3\", \"readAt\": \"2026-03-01T00:00:00+01:00\", \"value\": \"1410\"},
  {\"meterId\": \"$METER\", \"deviceReadingId\": \"r-2\", \"readAt\": \"2026-02-01T00:00:00+01:00\", \"value\": \"1186\"},
  {\"meterId\": \"$METER\", \"deviceReadingId\": \"r-x\", \"readAt\": \"2026-02-10T00:00:00+01:00\", \"value\": \"7\"},
  {\"meterId\": \"$METER\", \"deviceReadingId\": \"r-1\", \"readAt\": \"2026-01-16T00:00:00+01:00\", \"value\": \"1090.5\"}
]}" | jq -c '.results[] | {index, outcome, status: .reading.status, anomaly: .reading.anomaly}'
```
```text
{"index":0,"outcome":"CREATED","status":"VALID","anomaly":null}
{"index":1,"outcome":"CREATED","status":"VALID","anomaly":null}
{"index":2,"outcome":"CREATED","status":"ANOMALOUS","anomaly":"BELOW_PREVIOUS"}
{"index":3,"outcome":"CREATED","status":"VALID","anomaly":null}
```

**5. Consumption for January**, local midnight to local midnight (23:00 UTC).

```bash
curl -s "$API/meters/$METER/consumption?from=2025-12-31T23:00:00Z&to=2026-01-31T23:00:00Z" \
  | jq -c '{registerAtFrom, registerAtTo, quantity}'
```
```text
{"registerAtFrom":"1000.000000","registerAtTo":"1186.000000","quantity":"186.000000"}
```

**6. Bill January.** 186 kWh: 100 in the first block, 86 in the second, and 31 days of standing
charge. Each line is rounded once; the total is their sum. Running the same period again
returns the same invoice (200).

```bash
JAN=$(curl -s -X POST $API/accounts/$ACCOUNT/invoices -H "$JSON" \
  -d '{"periodStart": "2026-01-01", "periodEnd": "2026-02-01"}')
echo "$JAN" | jq -c '.lines[] | {description, quantity, unitPrice, amount: .amount.amount}'
echo "$JAN" | jq -c '{status, total: .total.amount}'
INVOICE=$(echo "$JAN" | jq -r .id)
curl -s -o /dev/null -w '%{http_code}\n' -X POST $API/accounts/$ACCOUNT/invoices -H "$JSON" \
  -d '{"periodStart": "2026-01-01", "periodEnd": "2026-02-01"}'
```
```text
{"description":"Energy, tier 1 (0–100 kWh)","quantity":"100.000000","unitPrice":"0.28","amount":"28.00"}
{"description":"Energy, tier 2 (above 100 kWh)","quantity":"86.000000","unitPrice":"0.34","amount":"29.24"}
{"description":"Standing charge, 31 days","quantity":"31","unitPrice":"0.45","amount":"13.95"}
{"status":"DRAFT","total":"71.19"}
200
```

**7. Bill February, across the tariff change.** The period splits on 15 February. The first
14 days are tiered, with the 100 kWh block scaled to 14/28 of the period (50 kWh). The last 14
days are priced by band: the register grows 8 kWh a day, so 15 peak hours a day are 70 kWh
and 9 off-peak hours 42 kWh. 224 kWh were metered; 224 are billed.

```bash
curl -s -X POST $API/accounts/$ACCOUNT/invoices -H "$JSON" \
  -d '{"periodStart": "2026-02-01", "periodEnd": "2026-03-01"}' \
  | jq -c '.lines[] | {segment: .segmentStart, description, quantity, amount: .amount.amount}'
```
```text
{"segment":"2026-02-01","description":"Energy, tier 1 (0–50 kWh)","quantity":"50.000000","amount":"14.00"}
{"segment":"2026-02-01","description":"Energy, tier 2 (above 50 kWh)","quantity":"62.000000","amount":"21.08"}
{"segment":"2026-02-01","description":"Standing charge, 14 days","quantity":"14","amount":"6.30"}
{"segment":"2026-02-15","description":"Energy, PEAK","quantity":"70.000000","amount":"26.60"}
{"segment":"2026-02-15","description":"Energy, OFF_PEAK","quantity":"42.000000","amount":"9.24"}
{"segment":"2026-02-15","description":"Standing charge, 14 days","quantity":"14","amount":"7.00"}
```

**8. Issue January.** The status change, the ledger entry and the `invoice.issued` event are
one transaction. The balance is derived from the ledger.

```bash
curl -s -X POST $API/invoices/$INVOICE/issue | jq -c '{status, total: .total.amount}'
curl -s $API/accounts/$ACCOUNT/balance | jq -c '{receivable: .receivable.amount, revenue: .revenue.amount, cash: .cash.amount}'
```
```text
{"status":"ISSUED","total":"71.19"}
{"receivable":"71.19","revenue":"71.19","cash":"0.00"}
```

**9. Pay it.** A partial payment; its retry under the same `Idempotency-Key` (replayed, not
paid twice); an overpayment, refused with what is outstanding; the payment that settles it.

```bash
PAY='{"amount": "50.00", "currency": "EUR"}'
curl -s -X POST $API/invoices/$INVOICE/payments -H "$JSON" -H 'Idempotency-Key: pay-7f3a' -d "$PAY" \
  | jq -c '{status: .invoice.status, paid: .invoice.amountPaid.amount, replayed}'
curl -s -X POST $API/invoices/$INVOICE/payments -H "$JSON" -H 'Idempotency-Key: pay-7f3a' -d "$PAY" \
  | jq -c '{status: .invoice.status, paid: .invoice.amountPaid.amount, replayed}'
curl -s -X POST $API/invoices/$INVOICE/payments -H "$JSON" -H 'Idempotency-Key: pay-9b1c' \
  -d '{"amount": "30.00", "currency": "EUR"}' | jq -c '{status, code, outstanding}'
curl -s -X POST $API/invoices/$INVOICE/payments -H "$JSON" -H 'Idempotency-Key: pay-c4d2' \
  -d '{"amount": "21.19", "currency": "EUR"}' | jq -c '{status: .invoice.status, paid: .invoice.amountPaid.amount}'
```
```text
{"status":"ISSUED","paid":"50.00","replayed":false}
{"status":"ISSUED","paid":"50.00","replayed":true}
{"status":409,"code":"OVERPAYMENT","outstanding":"21.19"}
{"status":"PAID","paid":"71.19"}
```

**10. The books.** Three balanced entries; the events were published by the relay, which polls
every second; debits equal credits.

```bash
curl -s $API/accounts/$ACCOUNT/balance | jq -c '{receivable: .receivable.amount, revenue: .revenue.amount, cash: .cash.amount}'
curl -s $API/accounts/$ACCOUNT/journal | jq -c '.[] | {kind, lines: [.lines[] | "\(.side) \(.account) \(.amount.amount)"]}'
sleep 2
curl -s "$API/outbox/events?limit=5" | jq -c '.[] | {eventType, attempts, published: (.publishedAt != null)}'
curl -s $API/ledger/trial-balance | jq -c '.currencies[] | {currency, debits, credits, balanced}'
```
```text
{"receivable":"0.00","revenue":"71.19","cash":"71.19"}
{"kind":"INVOICE_ISSUED","lines":["DEBIT ACCOUNTS_RECEIVABLE 71.19","CREDIT REVENUE 71.19"]}
{"kind":"PAYMENT_RECEIVED","lines":["DEBIT CASH 50.00","CREDIT ACCOUNTS_RECEIVABLE 50.00"]}
{"kind":"PAYMENT_RECEIVED","lines":["DEBIT CASH 21.19","CREDIT ACCOUNTS_RECEIVABLE 21.19"]}
{"eventType":"invoice.paid","attempts":1,"published":true}
{"eventType":"invoice.issued","attempts":1,"published":true}
{"currency":"EUR","debits":"142.38","credits":"142.38","balanced":true}
```

<!-- walkthrough:end -->

The default publisher writes each event to the application log:

```text
INFO … d.m.outbox.LoggingOutboxPublisher : published invoice.paid 8db17c9e-… for invoice 25d16131-…: {"total": "71.19", "status": "PAID", "currency": "EUR", …}
```

---

## Architecture

A modular monolith, packaged by feature. Each package exposes an interface and immutable
records; its `Jdbc*` implementation is package-private. The ledger and the outbox are
infrastructure that billing and payments post into, never the other way round. Flyway owns the
schema; PostgreSQL owns the invariants.

```mermaid
flowchart LR
    client([HTTP client / device gateway])

    subgraph app["Spring Boot 4.2 (JdbcTemplate, no ORM)"]
        direction LR
        tariffs[tariffs<br/>versions, tiers,<br/>time-of-use]
        accounts[accounts<br/>accounts, meters]
        readings[readings<br/>idempotent ingestion,<br/>anomalies]
        consumption["consumption<br/>CumulativeRegister R(t)"]
        billing[billing<br/>InvoiceCalculator,<br/>state machine]
        payments[payments<br/>Idempotency-Key]
        ledger[ledger<br/>PostingRules]
        outbox[outbox<br/>relay, SKIP LOCKED]
        money[[shared.money<br/>Money]]
    end

    publisher([OutboxPublisher<br/>logging by default])
    pg[(PostgreSQL 17<br/>constraints, deferred triggers,<br/>EXCLUDE, row locks)]

    client --> tariffs & accounts & readings & consumption & billing & payments & ledger
    readings --> accounts
    consumption --> readings
    billing --> accounts & tariffs & consumption & ledger & outbox
    payments --> billing & ledger
    outbox -. relay .-> publisher
    tariffs & accounts & readings & billing & payments & ledger & outbox --> pg
```

Issuing an invoice, in one transaction:

```mermaid
sequenceDiagram
    participant C as Client
    participant B as BillingService
    participant DB as PostgreSQL
    participant R as Outbox relay
    C->>B: POST /invoices/{id}/issue
    B->>DB: SELECT … FOR UPDATE (invoice)
    B->>DB: UPDATE invoices SET status = 'ISSUED'
    Note over DB: invoices_guard trigger checks the transition
    B->>DB: INSERT journal entry + 2 lines (DR receivable, CR revenue)
    B->>DB: INSERT outbox_events (invoice.issued)
    B->>DB: COMMIT
    Note over DB: deferred triggers: entry balanced,<br/>total = Σ lines, amount_paid = Σ payments
    B-->>C: 200 ISSUED
    R->>DB: SELECT … FOR UPDATE SKIP LOCKED
    R->>R: publish(event)
    R->>DB: UPDATE published_at, then COMMIT
```

```
src/main/java/dev/meteredbilling
├── shared/        Money (shared/money), base exceptions, constraint-name reader, clock
├── tariffs/       Tariff, TariffVersion, TieredPricing, TimeOfUsePricing, DailyWindow
├── accounts/      Account, Meter
├── readings/      ReadingIngestion: idempotency, classification, batch
├── consumption/   CumulativeRegister, ConsumptionService
├── billing/       InvoiceCalculator (pure), BillingService, InvoiceStatus
├── payments/      PaymentService
├── ledger/        PostingRules, Ledger, balances, trial balance
├── outbox/        Outbox, OutboxRelay, OutboxPublisher
└── web/           problem details, JSON decimals as strings, OpenAPI
src/main/resources/db/migration/V1__tariffs.sql … V6__payments.sql
```

---

## The billing model

**Readings → consumption.** Valid readings define the register R(t), linear between readings.
Usage over `[from, to)` is `R(to) − R(from)`, so it is additive by construction: splitting a
period anywhere never creates or loses a watt-hour. Before a meter's first reading R is flat;
after its last reading R is unknown and the period is `READINGS_INCOMPLETE`. A gap spreads its
usage evenly. See [ADR 002](docs/adr/002-cumulative-readings-and-pro-rating.md).

**Tariffs.** A tariff has a currency, a time zone and append-only versions, each effective from
local midnight of a date. A version prices energy in tiers (cumulative blocks per billing
period) or by time-of-use bands whose daily windows must partition the day, plus a standing
charge per day. A version cannot be added inside a period that has already been invoiced.

**A billing run** for `(account, [start, end))`:

1. splits the period at every tariff version change;
2. for each segment, reads energy from every meter's register over the segment (tiered) or over
   each band interval (time-of-use), where band windows are local wall-clock time and follow
   daylight saving: the 00:00–07:00 window is 6 h long on 29 March 2026 in Berlin and 8 h on
   25 October;
3. scales tier thresholds by the segment's share of the period's days;
4. adds the standing charge for each local day of the segment;
5. rounds each line once, HALF_EVEN, to the currency's minor unit; the total is the sum of the
   lines. See [ADR 001](docs/adr/001-rounding-policy.md).

**Invoices**: DRAFT → ISSUED → PAID, and DRAFT or ISSUED → VOID. Issuing posts DR receivable /
CR revenue and writes `invoice.issued`. Voiding an issued invoice is allowed only with nothing
paid; it posts the exact reverse and writes `invoice.voided`. Voiding a draft posts and
announces nothing. A zero-total invoice cannot be issued.

**Payments**: partial payments are accepted; the one that reaches the total settles the
invoice (PAID, `invoice.paid`) and posts DR cash / CR receivable like every payment.
**Overpayment is rejected** with the outstanding amount; there is no customer credit. See
[ADR 003](docs/adr/003-idempotency-strategy.md).

---

## How correctness is enforced

Every rule below is checked in the application **and**, where marked, by PostgreSQL itself,
so a migration script or a manual `psql` session cannot break it either. Database rules raise
with a constraint name, which the API returns in the problem detail.

| Invariant | Where it is enforced | Test that proves it |
|---|---|---|
| Money is only rounded once per invoice line, HALF_EVEN, at the currency's minor unit | `Money.rounded` is the only rounding call; the `Money` constructor rejects lossy amounts | `MoneyTest`, `MoneyProperties` (drift ≤ ½ unit per line), `InvoiceCalculatorTest.roundingPerLine` |
| An invoice total is the sum of its rounded lines | `InvoiceCalculator.total`; **DB**: deferred trigger `invoice_total_is_sum_of_lines` | `InvoiceCalculatorProperties`, `BillingIT.totalIsSumOfLines` |
| No decimal is ever rounded silently on its way into the database | **DB**: `numeric` domains with `CHECK (scale(VALUE) <= n)` instead of `numeric(p,s)` | `TariffIT.noSilentRounding`, `ReadingIngestionIT…noSilentRounding` |
| No `double` or `float` in production code | ArchUnit custom condition (fields, signatures, `doubleValue()` calls) | `ArchitectureTest.noFloatingPoint` |
| A reading is stored once per `(meter, device id)`; replay = same result, different payload = 409 | per-meter row lock; **DB**: `uq_meter_readings_device_reading` | `ReadingIngestionIT.Idempotency` (incl. 16 concurrent deliveries → 1 row) |
| The valid register never decreases; anomalies are kept and excluded | classification under the meter lock; **DB**: trigger `meter_readings_monotonic` | `ReadingIngestionIT.Classification`, `…DatabaseInvariants.monotonicTrigger`, `ConsumptionIT` |
| Readings, ledger entries and payments are append-only | **DB**: `BEFORE UPDATE OR DELETE` triggers | `ReadingIngestionIT…appendOnly`, `LedgerIT…appendOnly`, `PaymentsIT…appendOnly` |
| Consumption is additive; billed energy equals metered energy | `R(to) − R(from)` by construction | `CumulativeRegisterProperties` (2,000 tries), `InvoiceCalculatorProperties` |
| Time-of-use bands partition the day and every real interval, across DST | `TimeOfUsePricing` constructor; `instantOf` maps local time monotonically | `TimeOfUsePricingTest` (23 h / 25 h days), `TimeOfUseProperties` (6 zones) |
| Tariff versions are immutable and never start inside an invoiced period | append-only check under `FOR UPDATE`; billing reads under `FOR SHARE`; **DB**: triggers | `TariffIT.versionsAreImmutableInTheDatabase`, `BillingIT.tariffHistoryIsFrozen` |
| One live invoice per account and period, and no overlapping periods | account row lock; **DB**: `EXCLUDE USING gist (account_id WITH =, daterange(…) WITH &&) WHERE status <> 'VOID'` | `BillingIT` (16 concurrent runs → 1 invoice; 8 overlapping → 1 wins; plain SQL refused) |
| DRAFT → ISSUED → PAID / VOID only; what was billed never changes | `InvoiceStatus`; **DB**: `invoices_guard`, `invoice_lines_guard`, `invoices_paid_iff_settled` | `InvoiceStatusTest` (all 16 pairs), `InvoiceLifecycleIT.Immutability`, `…concurrentIssue` |
| Every journal entry balances (≥ 2 lines, debits = credits) | `JournalEntry` constructor; **DB**: deferred constraint triggers, checked at `COMMIT` | `LedgerIT.DeferredBalance`, `LedgerProperties` |
| Nothing is posted twice | **DB**: partial unique indexes per invoice and per payment | `LedgerIT.noDoublePosting`, `InvoiceLifecycleIT.twice` |
| Receivable = what is outstanding, per account | `PostingRules`; balances derived from the ledger only | `LedgerProperties` (500 random sequences), `LedgerStormIT` (400 concurrent operations) |
| A payment key pays once; an invoice is never overpaid | invoice row lock; **DB**: `uq_payments_idempotency_key`, `amount_paid <= total`, deferred `amount_paid = Σ payments` | `PaymentsIT` (8 requests, 1 key → 1 payment; 10 × 10.00 on 71.19 → exactly 7 accepted) |
| State change, ledger entry and event commit together or not at all | `Ledger` and `Outbox` are `Propagation.MANDATORY` | `InvoiceLifecycleIT.atomic`, `OutboxIT.rollbackLeavesNothing` |
| Each event is claimed by one relay, retried with backoff, in order per invoice | `FOR UPDATE SKIP LOCKED`; `NOT EXISTS` older pending event | `OutboxIT` (4 relays × 200 events → each published once; backoff; ordering) |
| Package boundaries: no cycles, `Money` depends on the JDK only, no JPA | ArchUnit | `ArchitectureTest` |

---

## Testing

```bash
./mvnw verify
```

Integration tests run against a real `postgres:17-alpine` started by Testcontainers. No H2 and
no mocked repositories: the invariants under test are deferred triggers, exclusion constraints,
row locks and `SKIP LOCKED`. Isolation comes from truncating tables, not rolled-back
transactions, because the concurrency tests need real commits from several connections and the
deferred checks only fire at commit.

The last clean run on the development machine (`./mvnw clean verify`, dependencies already
downloaded): **183 tests, 0 failures, 32 s wall clock**.

| Kind | Classes | Tests |
|---|---|---:|
| Unit | `MoneyTest`, `TimeOfUsePricingTest`, `TieredPricingTest`, `TariffTest`, `CumulativeRegisterTest`, `InvoiceCalculatorTest`, `InvoiceStatusTest`, `ArchitectureTest` | 83 |
| Property (jqwik) | `MoneyProperties`, `TieredPricingProperties`, `TimeOfUseProperties`, `CumulativeRegisterProperties`, `InvoiceCalculatorProperties`, `LedgerProperties` | 14 |
| Integration | `TariffIT`, `ReadingIngestionIT`, `ConsumptionIT`, `BillingIT`, `InvoiceLifecycleIT`, `PaymentsIT`, `LedgerIT`, `LedgerStormIT`, `OutboxIT`, `ApiIT` | 86 |

**A property test found a real bug.** The first version mapped time-of-use window boundaries to
instants with `ZonedDateTime.of`, which moves a time inside a spring-forward gap *forward by the
length of the gap*. On 8 March 2026 in New York, 02:01 became 03:01 EDT, after the 03:00
boundary of the next window, and two bands overlapped by a minute. `TimeOfUseProperties` caught
it; the fix maps gap times to the transition instant, and a regression test pins the case. The
property was then sharpened (boundaries clustered around 02:00, ranges near transitions): with
the old mapping it fails in 5 of 5 runs, with the fix it passes 3 runs of 20,000 tries.

Where Docker Hub is unreachable or rate limited, point the tests at a mirror without touching
the code: `./mvnw verify -Dpostgres.image=mirror.gcr.io/library/postgres:17-alpine` (or the
`POSTGRES_IMAGE` environment variable).

CI (`.github/workflows/ci.yml`) runs `./mvnw -B verify` on `ubuntu-latest` with Temurin 21.

---

## Configuration

| Property / env var | Default | Meaning |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD`, `DB_POOL_SIZE` | local `billing` database | Datasource |
| `billing.outbox.relay.enabled` / `BILLING_OUTBOX_RELAY_ENABLED` | `true` | Run the scheduled relay in this instance |
| `billing.outbox.relay.poll-interval` | `1s` | Delay between relay runs |
| `billing.outbox.relay.batch-size` | `100` | Events claimed per run |
| `billing.outbox.relay.backoff-base` / `backoff-max` | `1s` / `5m` | Retry delay: base × 2^(attempts−1), capped |

The `billing`/`billing` credentials in `docker-compose.yml`, `application.yml` and the test
container are local development credentials only.

**Stack.** Java 21, Spring Boot 4.2.0 (Spring Framework 7.1, Jackson 3), PostgreSQL 17,
Flyway, `JdbcTemplate`, Bean Validation, springdoc-openapi 3.2, Actuator; JUnit 6, AssertJ,
Testcontainers 2.0, jqwik 1.10, ArchUnit 1.5. Boot 4 rather than 3.x: 4.0 has been GA since
November 2025 and 4.2.0 is the current release, while the newest 3.x on Maven Central is 3.5.16
from June 2026, at the end of the 3.5 line's open-source support. A new project starts on the
supported generation; springdoc 3.2.1 is built against Boot 4.2.0.

---

## Limitations

Deliberately out of scope: authentication and tenancy, a UI, a message broker (the outbox
publisher logs), taxes (VAT), currency conversion, and dunning.

Known simplifications, each a reasonable next step:

* **Register resets are not healed.** After a genuine reset every later reading is flagged
  `BELOW_PREVIOUS` until someone acts; there is no meter-replacement flow. Classification is
  first-come and never revised, so a spike accepted as valid flags the readings after it.
* **Gaps are interpolated linearly**, including across time-of-use bands. That is an estimate;
  the response does not yet say how much of a quantity came from a gap.
* **No customer credit.** Overpayment is rejected; refunds, credit notes and voiding a paid or
  partially paid invoice are not supported.
* **Tier allowances are pro-rated by days** when a tariff changes mid-period. Utilities differ
  on this; it is one function to change.
* **One tariff per account**, no tariff switch for an account.
* **Invoice ids are UUIDs.** Jurisdictions that require gapless sequential invoice numbers (as
  Germany does) would need a numbering sequence assigned at issue.
* **Only successful payments consume an `Idempotency-Key`**; a refused request can be retried
  with the same key.
* **Outbox delivery is at least once**, consumers deduplicate on `eventId`; a failing event
  blocks later events of the same invoice until it succeeds, with no dead-letter state.
* **No performance figures.** Nothing here has been load tested or benchmarked; the indexes
  follow the queries, but no number in this README is a throughput or latency claim.
* List endpoints are not paginated.

---

## Architecture Decision Records

| ADR | Decision |
|---|---|
| [001](docs/adr/001-rounding-policy.md) | Round once per invoice line, HALF_EVEN, at the currency's minor unit |
| [002](docs/adr/002-cumulative-readings-and-pro-rating.md) | Cumulative readings, pro-rating by the register, anomalies kept as evidence |
| [003](docs/adr/003-idempotency-strategy.md) | Idempotency by natural keys enforced in the database; overpayment rejected |
| [004](docs/adr/004-ledger-invariants-in-the-database.md) | Double-entry invariants live in the database |
| [005](docs/adr/005-transactional-outbox.md) | A transactional outbox instead of dual writes |
| [006](docs/adr/006-jdbctemplate-over-jpa.md) | `JdbcTemplate` and SQL over JPA/Hibernate |

## License

[MIT](LICENSE)
