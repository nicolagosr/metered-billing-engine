package dev.meteredbilling.billing;

import dev.meteredbilling.shared.money.Money;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

public record Invoice(UUID id, UUID accountId, BillingPeriod period, InvoiceStatus status, Currency currency,
                      Money total, Money amountPaid, List<InvoiceLine> lines, Instant createdAt, Instant issuedAt,
                      Instant paidAt, Instant voidedAt) {

    public Money outstanding() {
        return status == InvoiceStatus.ISSUED ? total.minus(amountPaid) : Money.zero(currency);
    }
}
