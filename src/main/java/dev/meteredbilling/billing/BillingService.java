package dev.meteredbilling.billing;

import dev.meteredbilling.shared.money.Money;
import java.util.List;
import java.util.UUID;

public interface BillingService {

    /**
     * Bills {@code accountId} for {@code period}, creating a DRAFT invoice, or returns the live
     * invoice that already exists for exactly that period. Runs for one account serialise on a
     * lock of the account; the {@code invoices_no_overlap} exclusion constraint guarantees one
     * live invoice per account and period even without it.
     *
     * @throws PeriodOverlapsException the period overlaps a different live invoice
     * @throws dev.meteredbilling.consumption.ReadingsIncompleteException a meter has no reading at or after the end
     * @throws dev.meteredbilling.tariffs.NoTariffInEffectException the period starts before the tariff
     */
    BillingRun run(UUID accountId, BillingPeriod period);

    Invoice get(UUID invoiceId);

    List<Invoice> invoices(UUID accountId);

    /** DRAFT → ISSUED: posts receivable/revenue and writes {@code invoice.issued}, in one transaction. */
    Invoice issue(UUID invoiceId);

    /**
     * DRAFT → VOID discards a draft. ISSUED → VOID (only with nothing paid) posts the reversing
     * entry and writes {@code invoice.voided}.
     */
    Invoice voidInvoice(UUID invoiceId);

    /** Reads an invoice under {@code FOR UPDATE}, in the caller's transaction. */
    Invoice lockForPayment(UUID invoiceId);

    /**
     * Adds {@code amount} to what was paid on a locked ISSUED invoice; settles it (PAID, and
     * {@code invoice.paid}) when it reaches the total. The caller has checked the amount.
     */
    Invoice applyPayment(UUID invoiceId, Money amount);
}
