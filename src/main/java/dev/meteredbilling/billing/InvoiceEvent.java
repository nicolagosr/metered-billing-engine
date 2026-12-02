package dev.meteredbilling.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Payload of {@code invoice.issued}, {@code invoice.paid} and {@code invoice.voided}. */
record InvoiceEvent(UUID invoiceId, UUID accountId, String status, LocalDate periodStart, LocalDate periodEnd,
                    String currency, BigDecimal total, BigDecimal amountPaid) {

    static InvoiceEvent of(Invoice invoice) {
        return new InvoiceEvent(invoice.id(), invoice.accountId(), invoice.status().name(), invoice.period().start(),
                invoice.period().end(), invoice.currency().getCurrencyCode(), invoice.total().amount(),
                invoice.amountPaid().amount());
    }
}
