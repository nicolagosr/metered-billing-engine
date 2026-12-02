package dev.meteredbilling.payments;

import dev.meteredbilling.billing.Invoice;

/** The payment, the invoice as it stands now, and whether this call replayed an earlier one. */
public record PaymentResult(Payment payment, Invoice invoice, boolean replayed) {
}
