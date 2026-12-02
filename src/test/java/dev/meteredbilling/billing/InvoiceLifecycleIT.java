package dev.meteredbilling.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.accounts.Account;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.ledger.AccountBalance;
import dev.meteredbilling.ledger.EntryKind;
import dev.meteredbilling.ledger.JournalEntry;
import dev.meteredbilling.ledger.Ledger;
import dev.meteredbilling.outbox.Outbox;
import dev.meteredbilling.outbox.OutboxEvent;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.Constraints;
import dev.meteredbilling.shared.money.Money;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class InvoiceLifecycleIT extends IntegrationTest {

    @Autowired
    BillingService billing;
    @Autowired
    Ledger ledger;
    @Autowired
    Outbox outbox;
    @Autowired
    PlatformTransactionManager transactions;

    private Account account;
    private Invoice draft;

    @BeforeEach
    void setUp() {
        account = anAccount(aTariff(LocalDate.parse("2025-01-01"), "0.45", twoTiers("100", "0.28", "0.34")));
        Meter meter = aMeter(account);
        read(meter, "jan", "2025-12-31T23:00:00Z", "1000");
        read(meter, "feb", "2026-01-31T23:00:00Z", "1186");
        draft = billing.run(account.id(), BillingIT.JANUARY).invoice();
    }

    private static Money eur(String amount) {
        return Money.of(amount, "EUR");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    @Nested
    @DisplayName("issuing")
    class Issuing {

        @Test
        @DisplayName("posts receivable/revenue and writes invoice.issued with the status change")
        void issue() {
            Invoice issued = billing.issue(draft.id());

            assertThat(issued.status()).isEqualTo(InvoiceStatus.ISSUED);
            assertThat(issued.issuedAt()).isNotNull();
            assertThat(ledger.entries(account.id())).singleElement().satisfies(e -> {
                assertThat(e.kind()).isEqualTo(EntryKind.INVOICE_ISSUED);
                assertThat(e.invoiceId()).isEqualTo(draft.id());
            });
            assertThat(ledger.balance(account.id()).receivable()).isEqualTo(eur("71.19"));
            assertThat(outbox.events(draft.id())).singleElement().satisfies(e -> {
                assertThat(e.eventType()).isEqualTo("invoice.issued");
                assertThat(e.payload()).contains("\"total\": \"71.19\"").contains("\"status\": \"ISSUED\"");
            });
        }

        @Test
        @DisplayName("issuing twice is an illegal transition and posts nothing more")
        void twice() {
            billing.issue(draft.id());

            assertThatThrownBy(() -> billing.issue(draft.id()))
                    .isInstanceOf(IllegalTransitionException.class);
            assertThat(ledger.entries(account.id())).hasSize(1);
            assertThat(outbox.events(draft.id())).hasSize(1);
        }

        @Test
        @DisplayName("8 concurrent issues: one succeeds, one entry, one event")
        void concurrentIssue() throws Exception {
            List<Callable<Invoice>> issues = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                issues.add(() -> billing.issue(draft.id()));
            }

            List<Object> outcomes = race(issues);

            assertThat(outcomes).filteredOn(o -> o instanceof Invoice).hasSize(1);
            assertThat(outcomes).filteredOn(o -> o instanceof IllegalTransitionException).hasSize(7);
            assertThat(count("journal_entries")).isEqualTo(1);
            assertThat(count("outbox_events")).isEqualTo(1);
        }

        @Test
        @DisplayName("state, ledger and outbox commit together or not at all")
        void atomic() {
            // Pre-empt the ledger: a balanced INVOICE_ISSUED entry for this invoice already exists,
            // so the issue's own posting hits uq_journal_entries_issue after the status UPDATE.
            new TransactionTemplate(transactions).executeWithoutResult(s -> {
                UUID entry = jdbc.queryForObject("""
                        INSERT INTO journal_entries (account_id, kind, invoice_id, currency, description)
                        VALUES (?, 'INVOICE_ISSUED', ?, 'EUR', 'planted') RETURNING id
                        """, UUID.class, account.id(), draft.id());
                jdbc.update("INSERT INTO journal_lines (entry_id, ledger_account, side, amount) VALUES (?, 'CASH', 'DEBIT', 1)", entry);
                jdbc.update("INSERT INTO journal_lines (entry_id, ledger_account, side, amount) VALUES (?, 'CASH', 'CREDIT', 1)", entry);
            });

            assertThatThrownBy(() -> billing.issue(draft.id())).isInstanceOf(DataIntegrityViolationException.class);

            assertThat(billing.get(draft.id()).status()).isEqualTo(InvoiceStatus.DRAFT);
            assertThat(outbox.events(draft.id())).isEmpty();
        }

        @Test
        @DisplayName("an invoice with nothing to bill cannot be issued")
        void zeroTotal() {
            Account empty = anAccount(aTariff(LocalDate.parse("2025-01-01"), "0", twoTiers("100", "0.28", "0.34")));
            Invoice nothing = billing.run(empty.id(), BillingIT.JANUARY).invoice();

            assertThatThrownBy(() -> billing.issue(nothing.id()))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(e -> assertThat(((ConflictException) e).code()).isEqualTo("ZERO_TOTAL"));
        }
    }

    @Nested
    @DisplayName("an issued invoice is immutable, in the database")
    class Immutability {

        @BeforeEach
        void issue() {
            billing.issue(draft.id());
        }

        @Test
        void totalCannotChange() {
            assertThatThrownBy(() -> jdbc.update("UPDATE invoices SET total = 1 WHERE id = ?", draft.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoices_immutable"));
        }

        @Test
        void linesCannotChange() {
            assertThatThrownBy(() -> jdbc.update("UPDATE invoice_lines SET amount = 0 WHERE invoice_id = ?", draft.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoice_lines_frozen"));
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO invoice_lines (invoice_id, position, kind, description, tariff_version_id,
                                               segment_start, segment_end, quantity, unit, unit_price, amount)
                    SELECT invoice_id, 99, kind, description, tariff_version_id,
                           segment_start, segment_end, quantity, unit, unit_price, amount
                      FROM invoice_lines WHERE invoice_id = ? AND position = 1
                    """, draft.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoice_lines_frozen"));
        }

        @Test
        void cannotBeDeleted() {
            assertThatThrownBy(() -> jdbc.update("DELETE FROM invoices WHERE id = ?", draft.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoices_immutable"));
        }

        @Test
        @DisplayName("the trigger refuses transitions the service would never make")
        void illegalTransitionsInTheDatabase() {
            assertThatThrownBy(() -> jdbc.update("UPDATE invoices SET status = 'DRAFT', issued_at = NULL WHERE id = ?", draft.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoice_transition"));
            assertThatThrownBy(() -> jdbc.update("UPDATE invoices SET status = 'PAID' WHERE id = ?", draft.id()))
                    .as("PAID needs amount_paid = total")
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoices_paid_iff_settled"));
            jdbc.update("UPDATE invoices SET status = 'VOID' WHERE id = ?", draft.id());
            assertThatThrownBy(() -> jdbc.update("UPDATE invoices SET status = 'ISSUED' WHERE id = ?", draft.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoice_transition"));
        }
    }

    @Nested
    @DisplayName("voiding")
    class Voiding {

        @Test
        @DisplayName("voiding an issued invoice posts the exact reversal and writes invoice.voided")
        void voidIssued() {
            billing.issue(draft.id());

            Invoice voided = billing.voidInvoice(draft.id());

            assertThat(voided.status()).isEqualTo(InvoiceStatus.VOID);
            assertThat(ledger.entries(account.id())).extracting(JournalEntry::kind)
                    .containsExactly(EntryKind.INVOICE_ISSUED, EntryKind.INVOICE_VOIDED);
            assertThat(ledger.balance(account.id()))
                    .isEqualTo(new AccountBalance(account.id(), eur("0"), eur("0"), eur("0")));
            assertThat(outbox.events(draft.id())).extracting(OutboxEvent::eventType)
                    .containsExactly("invoice.issued", "invoice.voided");
        }

        @Test
        @DisplayName("voiding a draft posts nothing and announces nothing")
        void voidDraft() {
            assertThat(billing.voidInvoice(draft.id()).status()).isEqualTo(InvoiceStatus.VOID);

            assertThat(count("journal_entries")).isZero();
            assertThat(count("outbox_events")).isZero();
        }

        @Test
        @DisplayName("a void invoice is final")
        void voidIsFinal() {
            billing.voidInvoice(draft.id());

            assertThatThrownBy(() -> billing.issue(draft.id())).isInstanceOf(IllegalTransitionException.class);
            assertThatThrownBy(() -> billing.voidInvoice(draft.id())).isInstanceOf(IllegalTransitionException.class);
        }
    }
}
