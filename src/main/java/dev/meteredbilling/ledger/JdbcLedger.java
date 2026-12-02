package dev.meteredbilling.ledger;

import dev.meteredbilling.accounts.AccountService;
import dev.meteredbilling.shared.Timestamps;
import dev.meteredbilling.shared.money.Money;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class JdbcLedger implements Ledger {

    private final JdbcTemplate jdbc;
    private final AccountService accounts;

    JdbcLedger(JdbcTemplate jdbc, AccountService accounts) {
        this.jdbc = jdbc;
        this.accounts = accounts;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public JournalEntry postInvoiceIssued(UUID accountId, UUID invoiceId, Money total) {
        return post(accountId, EntryKind.INVOICE_ISSUED, invoiceId, null, "invoice " + invoiceId + " issued",
                PostingRules.invoiceIssued(total));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public JournalEntry postPaymentReceived(UUID accountId, UUID invoiceId, UUID paymentId, Money amount) {
        return post(accountId, EntryKind.PAYMENT_RECEIVED, invoiceId, paymentId,
                "payment " + paymentId + " for invoice " + invoiceId, PostingRules.paymentReceived(amount));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public JournalEntry postInvoiceVoided(UUID accountId, UUID invoiceId, Money total) {
        return post(accountId, EntryKind.INVOICE_VOIDED, invoiceId, null, "invoice " + invoiceId + " voided",
                PostingRules.invoiceVoided(total));
    }

    private JournalEntry post(UUID accountId, EntryKind kind, UUID invoiceId, UUID paymentId, String description,
                              List<JournalLine> lines) {
        Currency currency = lines.getFirst().amount().currency();
        JournalEntry.requireBalanced(currency, lines);
        UUID entryId = jdbc.queryForObject("""
                INSERT INTO journal_entries (account_id, kind, invoice_id, payment_id, currency, description)
                VALUES (?, ?, ?, ?, ?, ?)
                RETURNING id
                """, UUID.class, accountId, kind.name(), invoiceId, paymentId, currency.getCurrencyCode(), description);
        for (JournalLine line : lines) {
            jdbc.update("INSERT INTO journal_lines (entry_id, ledger_account, side, amount) VALUES (?, ?, ?, ?)",
                    entryId, line.account().name(), line.side().name(), line.amount().amount());
        }
        return entries("WHERE e.id = ?", entryId).getFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<JournalEntry> entries(UUID accountId) {
        accounts.get(accountId);
        return entries("WHERE e.account_id = ?", accountId);
    }

    private List<JournalEntry> entries(String where, Object arg) {
        record Row(UUID id, UUID accountId, EntryKind kind, UUID invoiceId, UUID paymentId, Currency currency,
                   String description, Instant postedAt) {
        }
        Map<UUID, Row> rows = new LinkedHashMap<>();
        Map<UUID, List<JournalLine>> lines = new LinkedHashMap<>();
        jdbc.query("""
                SELECT e.id, e.account_id, e.kind, e.invoice_id, e.payment_id, e.currency, e.description, e.posted_at,
                       l.ledger_account, l.side, l.amount
                  FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id
                """ + where + " ORDER BY e.posted_at, e.id, l.id", rs -> {
            UUID id = rs.getObject("id", UUID.class);
            Currency currency = Currency.getInstance(rs.getString("currency"));
            rows.computeIfAbsent(id, k -> {
                try {
                    return new Row(id, rs.getObject("account_id", UUID.class), EntryKind.valueOf(rs.getString("kind")),
                            rs.getObject("invoice_id", UUID.class), rs.getObject("payment_id", UUID.class), currency,
                            rs.getString("description"), Timestamps.instant(rs, "posted_at"));
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            lines.computeIfAbsent(id, k -> new ArrayList<>()).add(new JournalLine(
                    LedgerAccount.valueOf(rs.getString("ledger_account")), Side.valueOf(rs.getString("side")),
                    Money.of(rs.getBigDecimal("amount"), currency)));
        }, arg);
        return rows.values().stream().map(r -> new JournalEntry(r.id(), r.accountId(), r.kind(), r.invoiceId(),
                r.paymentId(), r.currency(), r.description(), lines.get(r.id()), r.postedAt())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public AccountBalance balance(UUID accountId) {
        Currency currency = accounts.get(accountId).currency();
        Map<LedgerAccount, BigDecimal> net = new EnumMap<>(LedgerAccount.class);
        jdbc.query("""
                SELECT l.ledger_account,
                       sum(CASE l.side WHEN 'DEBIT' THEN l.amount ELSE -l.amount END) AS debit_minus_credit
                  FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id
                 WHERE e.account_id = ?
                 GROUP BY l.ledger_account
                """, rs -> {
            net.put(LedgerAccount.valueOf(rs.getString("ledger_account")), rs.getBigDecimal("debit_minus_credit"));
        }, accountId);
        BigDecimal zero = BigDecimal.ZERO;
        return new AccountBalance(accountId,
                Money.of(net.getOrDefault(LedgerAccount.ACCOUNTS_RECEIVABLE, zero), currency),
                Money.of(net.getOrDefault(LedgerAccount.REVENUE, zero).negate(), currency),
                Money.of(net.getOrDefault(LedgerAccount.CASH, zero), currency));
    }

    @Override
    @Transactional(readOnly = true)
    public TrialBalance trialBalance() {
        Map<String, Map<LedgerAccount, BigDecimal>> perCurrency = new LinkedHashMap<>();
        Map<String, BigDecimal[]> totals = new LinkedHashMap<>();
        jdbc.query("""
                SELECT e.currency, l.ledger_account,
                       sum(l.amount) FILTER (WHERE l.side = 'DEBIT')  AS debits,
                       sum(l.amount) FILTER (WHERE l.side = 'CREDIT') AS credits
                  FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id
                 GROUP BY e.currency, l.ledger_account
                 ORDER BY e.currency, l.ledger_account
                """, rs -> {
            String currency = rs.getString("currency");
            BigDecimal debits = nonNull(rs.getBigDecimal("debits"));
            BigDecimal credits = nonNull(rs.getBigDecimal("credits"));
            perCurrency.computeIfAbsent(currency, k -> new EnumMap<>(LedgerAccount.class))
                    .put(LedgerAccount.valueOf(rs.getString("ledger_account")), debits.subtract(credits));
            BigDecimal[] t = totals.computeIfAbsent(currency, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            t[0] = t[0].add(debits);
            t[1] = t[1].add(credits);
        });
        List<TrialBalance.CurrencyTotals> result = new ArrayList<>();
        totals.forEach((currency, t) -> result.add(new TrialBalance.CurrencyTotals(
                currency, t[0], t[1], perCurrency.get(currency), t[0].compareTo(t[1]) == 0)));
        return new TrialBalance(result);
    }

    private static BigDecimal nonNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
