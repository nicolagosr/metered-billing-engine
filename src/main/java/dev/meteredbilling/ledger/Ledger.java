package dev.meteredbilling.ledger;

import dev.meteredbilling.shared.money.Money;
import java.util.List;
import java.util.UUID;

/**
 * Posts journal entries and derives balances from them. The posting methods require an
 * existing transaction ({@code Propagation.MANDATORY}): an entry is only ever written as
 * part of the business change it records.
 */
public interface Ledger {

    JournalEntry postInvoiceIssued(UUID accountId, UUID invoiceId, Money total);

    JournalEntry postPaymentReceived(UUID accountId, UUID invoiceId, UUID paymentId, Money amount);

    JournalEntry postInvoiceVoided(UUID accountId, UUID invoiceId, Money total);

    List<JournalEntry> entries(UUID accountId);

    AccountBalance balance(UUID accountId);

    TrialBalance trialBalance();
}
