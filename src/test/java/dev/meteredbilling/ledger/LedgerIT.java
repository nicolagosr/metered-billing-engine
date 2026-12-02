package dev.meteredbilling.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.accounts.Account;
import dev.meteredbilling.shared.Constraints;
import dev.meteredbilling.shared.money.Money;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class LedgerIT extends IntegrationTest {

    @Autowired
    Ledger ledger;
    @Autowired
    PlatformTransactionManager transactions;

    private TransactionTemplate tx;
    private Account account;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactions);
        account = anAccount(aTariff(LocalDate.parse("2026-01-01"), "0", twoTiers("100", "0.3", "0.3")));
    }

    private static Money eur(String amount) {
        return Money.of(amount, "EUR");
    }

    @Nested
    @DisplayName("posting rules")
    class Postings {

        @Test
        @DisplayName("issue, partial payment and void move receivable, revenue and cash as expected")
        void lifecycle() {
            UUID invoice = aDraftInvoiceRow(account);
            tx.executeWithoutResult(s -> ledger.postInvoiceIssued(account.id(), invoice, eur("120.00")));
            assertThat(ledger.balance(account.id()))
                    .isEqualTo(new AccountBalance(account.id(), eur("120.00"), eur("120.00"), eur("0")));

            tx.executeWithoutResult(s -> ledger.postPaymentReceived(account.id(), invoice, UUID.randomUUID(), eur("20.50")));
            assertThat(ledger.balance(account.id()))
                    .isEqualTo(new AccountBalance(account.id(), eur("99.50"), eur("120.00"), eur("20.50")));

            UUID other = aDraftInvoiceRow(account);
            tx.executeWithoutResult(s -> ledger.postInvoiceIssued(account.id(), other, eur("10.00")));
            tx.executeWithoutResult(s -> ledger.postInvoiceVoided(account.id(), other, eur("10.00")));
            AccountBalance balance = ledger.balance(account.id());
            assertThat(balance).isEqualTo(new AccountBalance(account.id(), eur("99.50"), eur("120.00"), eur("20.50")));
            assertThat(balance.receivable()).isEqualTo(balance.revenue().minus(balance.cash()));

            assertThat(ledger.entries(account.id())).extracting(JournalEntry::kind).containsExactly(
                    EntryKind.INVOICE_ISSUED, EntryKind.PAYMENT_RECEIVED, EntryKind.INVOICE_ISSUED,
                    EntryKind.INVOICE_VOIDED);
            assertThat(ledger.trialBalance().currencies()).singleElement()
                    .satisfies(c -> assertThat(c.balanced()).isTrue());
        }

        @Test
        @DisplayName("posting outside a transaction is refused: entries only exist as part of a business change")
        void requiresTransaction() {
            assertThatThrownBy(() -> ledger.postInvoiceIssued(account.id(), aDraftInvoiceRow(account), eur("1.00")))
                    .isInstanceOf(IllegalTransactionStateException.class);
        }

        @Test
        @DisplayName("an invoice cannot be posted as issued twice")
        void noDoublePosting() {
            UUID invoice = aDraftInvoiceRow(account);
            tx.executeWithoutResult(s -> ledger.postInvoiceIssued(account.id(), invoice, eur("5.00")));

            assertThatThrownBy(() -> tx.executeWithoutResult(s -> ledger.postInvoiceIssued(account.id(), invoice, eur("5.00"))))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("uq_journal_entries_issue"));
        }
    }

    @Nested
    @DisplayName("the database refuses an unbalanced ledger, at commit")
    class DeferredBalance {

        private UUID entry() {
            return jdbc.queryForObject("""
                    INSERT INTO journal_entries (account_id, kind, invoice_id, currency, description)
                    VALUES (?, 'INVOICE_ISSUED', ?, 'EUR', 'hand-written') RETURNING id
                    """, UUID.class, account.id(), aDraftInvoiceRow(account));
        }

        private void line(UUID entry, String account, String side, String amount) {
            jdbc.update("INSERT INTO journal_lines (entry_id, ledger_account, side, amount) VALUES (?, ?, ?, ?::numeric)",
                    entry, account, side, amount);
        }

        @Test
        @DisplayName("lines may be inserted one by one: the check waits for COMMIT")
        void balancedAtCommit() {
            tx.executeWithoutResult(s -> {
                UUID entry = entry();
                line(entry, "ACCOUNTS_RECEIVABLE", "DEBIT", "10.00");
                // Unbalanced at this point, and still fine: the constraint is deferred.
                line(entry, "REVENUE", "CREDIT", "7.00");
                line(entry, "REVENUE", "CREDIT", "3.00");
            });

            assertThat(ledger.entries(account.id())).singleElement()
                    .satisfies(e -> assertThat(e.lines()).hasSize(3));
        }

        @Test
        @DisplayName("debits different from credits: the whole transaction rolls back")
        void unbalanced() {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
                UUID entry = entry();
                line(entry, "ACCOUNTS_RECEIVABLE", "DEBIT", "10.00");
                line(entry, "REVENUE", "CREDIT", "9.99");
            }))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("journal_entry_balanced"));

            assertThat(jdbc.queryForObject("SELECT count(*) FROM journal_entries", Integer.class)).isZero();
        }

        @Test
        @DisplayName("an entry with one line, or none, does not balance")
        void tooFewLines() {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> entry()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("journal_entry_balanced"));
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> line(entry(), "CASH", "DEBIT", "1.00")))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("journal_entry_balanced"));
        }

        @Test
        @DisplayName("a line added later to a committed entry is checked too")
        void lateLine() {
            UUID invoice = aDraftInvoiceRow(account);
            JournalEntry posted = tx.execute(s -> ledger.postInvoiceIssued(account.id(), invoice, eur("5.00")));

            assertThatThrownBy(() -> tx.executeWithoutResult(s -> line(posted.id(), "CASH", "DEBIT", "1.00")))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("journal_entry_balanced"));
        }

        @Test
        @DisplayName("entries and lines are append-only")
        void appendOnly() {
            JournalEntry posted = tx.execute(s -> ledger.postInvoiceIssued(account.id(), aDraftInvoiceRow(account), eur("5.00")));

            assertThatThrownBy(() -> jdbc.update("UPDATE journal_lines SET amount = 6 WHERE entry_id = ?", posted.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("ledger_append_only"));
            assertThatThrownBy(() -> jdbc.update("DELETE FROM journal_entries WHERE id = ?", posted.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("ledger_append_only"));
        }

        @Test
        @DisplayName("a line amount must be positive; the side carries the sign")
        void positiveAmounts() {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
                UUID entry = entry();
                line(entry, "ACCOUNTS_RECEIVABLE", "DEBIT", "-1.00");
                line(entry, "REVENUE", "CREDIT", "-1.00");
            })).isInstanceOf(DataIntegrityViolationException.class);
        }
    }
}
