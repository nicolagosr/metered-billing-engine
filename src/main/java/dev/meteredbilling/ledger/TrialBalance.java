package dev.meteredbilling.ledger;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Total debits and credits per currency over the whole ledger; they are equal or the books are wrong. */
public record TrialBalance(List<CurrencyTotals> currencies) {

    public record CurrencyTotals(String currency, BigDecimal debits, BigDecimal credits,
                                 Map<LedgerAccount, BigDecimal> debitMinusCredit, boolean balanced) {
    }
}
