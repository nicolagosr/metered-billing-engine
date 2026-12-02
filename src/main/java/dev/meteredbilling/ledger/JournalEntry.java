package dev.meteredbilling.ledger;

import dev.meteredbilling.shared.money.Money;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

/** A balanced posting. The constructor refuses an unbalanced one; the database refuses it again at commit. */
public record JournalEntry(UUID id, UUID accountId, EntryKind kind, UUID invoiceId, UUID paymentId,
                           Currency currency, String description, List<JournalLine> lines, Instant postedAt) {

    public JournalEntry {
        lines = List.copyOf(lines);
        requireBalanced(currency, lines);
    }

    static void requireBalanced(Currency currency, List<JournalLine> lines) {
        if (lines.size() < 2) {
            throw new IllegalArgumentException("a journal entry needs at least two lines");
        }
        Money debits = Money.zero(currency);
        Money credits = Money.zero(currency);
        for (JournalLine line : lines) {
            if (line.side() == Side.DEBIT) {
                debits = debits.plus(line.amount());
            } else {
                credits = credits.plus(line.amount());
            }
        }
        if (!debits.equals(credits)) {
            throw new IllegalArgumentException("unbalanced entry: debits " + debits + ", credits " + credits);
        }
    }
}
