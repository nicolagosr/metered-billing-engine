# ADR 005: A transactional outbox instead of dual writes

**Status:** Accepted

## Context

Other systems need to know when an invoice is issued, paid or voided. Publishing to a broker
inside the request ("dual write") fails in both directions: commit then publish loses the event
if the process dies in between; publish then commit announces an invoice that may roll back.
No broker is in scope here, but the guarantee has to be designed in, not bolted on.

## Decision

* `invoice.issued`, `invoice.paid` and `invoice.voided` are rows in `outbox_events`, written by
  `Outbox.append` in the same transaction as the state change (`Propagation.MANDATORY`). The
  event exists if and only if the change committed.
* A relay polls (every second by default) and claims due rows with
  `SELECT … FOR UPDATE SKIP LOCKED LIMIT n`, so any number of relays (threads or instances) run
  without claiming the same row. It publishes each one through `OutboxPublisher` and records
  `published_at`, or the error, `attempts + 1` and `next_attempt_at = now + base × 2^(attempts-1)`
  capped at a maximum (1 s and 5 min by default).
* **Per-aggregate order**: a row is not claimed while an older row of the same aggregate is
  still pending, so `invoice.paid` never overtakes a failing `invoice.issued`.
* The default publisher logs. A real one (Kafka, SNS, a webhook) is a bean implementing
  `OutboxPublisher`.

## Consequences

* Delivery is **at least once**: if the relay publishes and then fails to commit, the event is
  published again. Consumers deduplicate on `eventId`.
* The relay publishes while holding row locks and a connection; a slow publisher slows the
  relay, not the request path. A publisher with its own timeouts is assumed.
* Per-aggregate order means an aggregate advances by one event per relay batch, and a poison
  event blocks its own aggregate (and only it) until it succeeds; there is no dead-letter state.
* `OutboxIT` checks rollback leaves no event, retries and backoff with a controllable clock,
  ordering behind a failing event, and four relays racing over 200 events with each one
  published exactly once.
