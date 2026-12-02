package dev.meteredbilling.ledger;

import dev.meteredbilling.shared.money.Money;

public record JournalLine(LedgerAccount account, Side side, Money amount) {

    public JournalLine {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("a journal line carries a positive amount; the side gives the sign");
        }
    }

    public static JournalLine debit(LedgerAccount account, Money amount) {
        return new JournalLine(account, Side.DEBIT, amount);
    }

    public static JournalLine credit(LedgerAccount account, Money amount) {
        return new JournalLine(account, Side.CREDIT, amount);
    }
}
