package dev.meteredbilling.billing;

/** The invoice for the requested period, and whether this run created it or found it. */
public record BillingRun(Invoice invoice, boolean created) {
}
