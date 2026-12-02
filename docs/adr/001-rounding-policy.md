# ADR 001: Round once per invoice line, HALF_EVEN, at the currency's minor unit

**Status:** Accepted

## Context

An invoice multiplies quantities (kWh to six decimals, days) by unit prices (up to six
decimals). The exact products have more decimals than any currency can pay, so something has
to round. Where it rounds decides whether the invoice adds up:

* Rounding the **total** only (sum the exact products, round once) gives lines that do not add
  up to the total a customer is asked to pay.
* Rounding **intermediate values** (per hour, per day, per meter) compounds error, and makes
  the result depend on how a period happens to be split.
* Three lines of exactly 0.005 EUR are 0.00 + 0.00 + 0.00 = 0.00 rounded per line, and
  0.015 → 0.02 rounded as a sum. Both are defensible; mixing them is not.

## Decision

* **Rounding happens in exactly one place**: `Money.rounded(exact, currency)`, called once per
  invoice line on `quantity × unitPrice`. Nothing else in the code turns an exact amount into
  money. The `Money` constructor never rounds: an amount with more decimals than the currency
  allows is rejected.
* **HALF_EVEN** (banker's rounding). It is unbiased: over many lines, halves round up as often
  as down, so systematic drift in one direction does not accumulate across a customer base.
* **Minor units come from ISO 4217** via `Currency.getDefaultFractionDigits()`: EUR 2, JPY and
  CLP 0, BHD 3. Currencies without a minor unit (XAU, XDR) are not billable.
* **The invoice total is the sum of the rounded line amounts.** The database checks it with a
  deferred constraint trigger (`invoice_total_is_sum_of_lines`), so no code path can store a
  total that its lines do not explain.
* **Nothing is rounded silently on the way into the database.** Decimal columns are plain
  `numeric` with a `CHECK (scale(VALUE) <= n)` domain instead of `numeric(p, s)`, which would
  round 0.1234567 to 0.123457 on insert without telling anyone.
* **No floating point anywhere.** `double` and `float` are banned from production code by an
  ArchUnit rule; decimals cross the API as JSON strings.

## Consequences

* An invoice can be reproduced and audited line by line: each amount is a pure function of
  two stored numbers and the currency.
* The total can differ from `round(Σ exact)` by up to half a minor unit per line.
  `MoneyProperties` checks that bound; `MoneyTest.roundingPointMatters` and
  `InvoiceCalculatorTest.roundingPerLine` pin the 0.005 example.
* Quantities themselves are rounded too, but not as money: interpolated register values are
  kept to 1e-6 kWh (ADR 002), and tier thresholds scaled for a partial period are rounded to
  1e-6 kWh. Neither creates or loses energy, because quantities are differences of register
  values and tier quantities are allocated, not rounded (`TieredPricingProperties`).
