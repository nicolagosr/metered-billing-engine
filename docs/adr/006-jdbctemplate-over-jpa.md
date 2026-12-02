# ADR 006: `JdbcTemplate` and SQL over JPA/Hibernate

**Status:** Accepted

## Context

The correctness of this system rests on things an ORM hides: the lock taken before a check
(`FOR NO KEY UPDATE` on an account, `FOR UPDATE` on an invoice, `FOR SHARE` on a tariff),
`SKIP LOCKED`, `ON CONFLICT DO NOTHING`, exclusion constraints, deferred constraint triggers,
and exact `numeric` values in and out.

## Decision

Persistence is `JdbcTemplate` with hand-written SQL. No JPA, no repositories derived from
method names. Flyway owns the schema. Each feature package exposes an interface and immutable
records; its `Jdbc*` implementation is package-private. ArchUnit rules check that, and that no
class depends on `jakarta.persistence`.

## Consequences

* **Locks are visible in the code that relies on them.** A reviewer reading `run()` sees the
  account lock that makes the billing run idempotent under concurrency, in the line before the
  check it protects.
* **No dirty checking or identity map.** State is re-read under the lock; there is no stale
  entity to flush over a concurrent change.
* **Exact decimals.** `BigDecimal` goes to `numeric` and back with its scale intact; nothing
  converts through `double`.
* **Cost:** row mapping is manual, and multi-row aggregates (an invoice and its lines, a tariff
  and its versions) are assembled by hand from a few queries. Acceptable at this size, and the
  queries are the ones a DBA would want to read anyway.
