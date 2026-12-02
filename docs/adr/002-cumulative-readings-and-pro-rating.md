# ADR 002: Cumulative readings, pro-rating by the register, and anomalies kept as evidence

**Status:** Accepted

## Context

Meters report a **cumulative** register (the odometer, not the trip meter): "at 10:15 the
register read 1 090.500 kWh". Readings arrive late, out of order, duplicated by retries, and
occasionally wrong: a register reset after a firmware update, a swapped meter, a corrupted
frame. Billing periods start and end at local midnight, which almost never coincides with a
reading.

## Decision

**Ingestion.** Every reading is stored, including the bad ones. `(meter_id, device_reading_id)`
is unique; a replay with the same instant and value returns the stored reading, a replay with a
different payload is `409 IDEMPOTENCY_CONFLICT` (ADR 003). Each reading is classified against
its nearest **valid** neighbours in time when it arrives:

| Condition | Status | Reason |
|---|---|---|
| a valid reading already exists at the same instant | `ANOMALOUS` | `DUPLICATE_TIMESTAMP` |
| lower than the valid reading just before it | `ANOMALOUS` | `BELOW_PREVIOUS` |
| higher than the valid reading just after it | `ANOMALOUS` | `ABOVE_NEXT` |
| otherwise | `VALID` | |

Anomalous readings are kept, listed (`GET /meters/{id}/readings?status=ANOMALOUS`) and excluded
from consumption. Classification is **never revised**: a valid reading stays valid, so an
invoice computed from the valid series can always be recomputed. Ingestion for one meter is
serialised on a row lock of the meter; a trigger (`meter_readings_monotonic`) refuses a valid
reading that would make the series decrease, and takes the same lock itself. Readings are
append-only. A batch is applied per meter in `read_at` order, each item in its own
transaction, so its classification does not depend on the order of the payload.

**Consumption.** The valid readings define R(t), linear between consecutive readings.
Consumption over `[from, to)` is **R(to) − R(from)**. Pro-rating the register rather than the
interval makes consumption additive by construction: for any b, use(a, c) = use(a, b) +
use(b, c) exactly, because R(b) cancels whatever rounding produced it. Splitting a period by
tariff version or by time-of-use band therefore never creates or loses a watt-hour.
Interpolated values are rounded HALF_EVEN to 1e-6 kWh.

Edge cases:

* **No reading before the start.** R is flat at the first valid reading. A meter is billed
  from its first reading; nothing is attributed before it (`startsAtFirstReading` in the
  consumption response says so).
* **No reading at or after the end.** The period is `409 READINGS_INCOMPLETE`, with the last
  covered instant. Usage is never extrapolated; a period waits for its closing reading.
* **A gap.** Usage in the gap is spread evenly over it, also across time-of-use bands. This is
  an estimate, and the only one the engine makes.
* **A single reading.** Zero usage up to it; incomplete after it.

## Consequences

* `CumulativeRegisterProperties` checks additivity, non-negativity and the whole-range total
  over random registers; `InvoiceCalculatorProperties` checks that the energy on an invoice
  equals the metered energy to the micro-kWh across random tariff histories.
* **A genuine register reset is not healed.** After a reset every later reading is
  `BELOW_PREVIOUS` until an operator acts; the engine has no meter-replacement or
  reset-acknowledgement flow. Likewise a spike that arrives before the readings after it is
  accepted as valid, and the readings after it are flagged. Both are visible, neither is silent.
* First-come classification means the outcome can depend on arrival order across separate
  requests (not within a batch). The alternative, reclassifying history, would change the
  input of invoices that were already issued.
