package dev.meteredbilling.ledger;

import static dev.meteredbilling.ledger.JournalLine.credit;
import static dev.meteredbilling.ledger.JournalLine.debit;
import static dev.meteredbilling.ledger.LedgerAccount.ACCOUNTS_RECEIVABLE;
import static dev.meteredbilling.ledger.LedgerAccount.CASH;
import static dev.meteredbilling.ledger.LedgerAccount.REVENUE;

import dev.meteredbilling.shared.money.Money;
import java.util.List;

/**
 * Which accounts each business event moves. The only place in the code that chooses a debit
 * or a credit; callers say what happened, not how to book it.
 */
public final class PostingRules {

    private PostingRules() {
    }

    /** Issuing an invoice: the customer now owes the total, and it is billed revenue. */
    public static List<JournalLine> invoiceIssued(Money total) {
        return List.of(debit(ACCOUNTS_RECEIVABLE, total), credit(REVENUE, total));
    }

    /** A payment: cash in, receivable down. */
    public static List<JournalLine> paymentReceived(Money amount) {
        return List.of(debit(CASH, amount), credit(ACCOUNTS_RECEIVABLE, amount));
    }

    /** Voiding an issued invoice reverses its issue entry exactly. */
    public static List<JournalLine> invoiceVoided(Money total) {
        return List.of(debit(REVENUE, total), credit(ACCOUNTS_RECEIVABLE, total));
    }
}
