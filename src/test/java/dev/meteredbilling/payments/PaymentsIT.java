package dev.meteredbilling.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.accounts.Account;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.billing.BillingPeriod;
import dev.meteredbilling.billing.BillingService;
import dev.meteredbilling.billing.Invoice;
import dev.meteredbilling.billing.InvoiceStatus;
import dev.meteredbilling.ledger.AccountBalance;
import dev.meteredbilling.ledger.Ledger;
import dev.meteredbilling.outbox.Outbox;
import dev.meteredbilling.outbox.OutboxEvent;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.Constraints;
import dev.meteredbilling.shared.IdempotencyConflictException;
import dev.meteredbilling.shared.money.CurrencyMismatchException;
import dev.meteredbilling.shared.money.Money;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PaymentsIT extends IntegrationTest {

    @Autowired
    BillingService billing;
    @Autowired
    PaymentService payments;
    @Autowired
    Ledger ledger;
    @Autowired
    Outbox outbox;
    @Autowired
    PlatformTransactionManager transactions;

    private Account account;
    /** 71.19 EUR, ISSUED. */
    private Invoice invoice;

    @BeforeEach
    void setUp() {
        account = anAccount(aTariff(LocalDate.parse("2025-01-01"), "0.45", twoTiers("100", "0.28", "0.34")));
        Meter meter = aMeter(account);
        read(meter, "jan", "2025-12-31T23:00:00Z", "1000");
        read(meter, "feb", "2026-01-31T23:00:00Z", "1186");
        read(meter, "mar", "2026-02-28T23:00:00Z", "1300");
        invoice = billing.issue(billing.run(account.id(),
                new BillingPeriod(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-02-01"))).invoice().id());
    }

    private static Money eur(String amount) {
        return Money.of(amount, "EUR");
    }

    private PaymentResult pay(String key, String amount) {
        return payments.record(invoice.id(), key, eur(amount));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    @Nested
    @DisplayName("partial and full payment")
    class Settlement {

        @Test
        @DisplayName("a partial payment reduces what is owed and leaves the invoice ISSUED")
        void partial() {
            PaymentResult result = pay("k-1", "20.00");

            assertThat(result.replayed()).isFalse();
            assertThat(result.invoice().status()).isEqualTo(InvoiceStatus.ISSUED);
            assertThat(result.invoice().amountPaid()).isEqualTo(eur("20.00"));
            assertThat(result.invoice().outstanding()).isEqualTo(eur("51.19"));
            assertThat(ledger.balance(account.id()))
                    .isEqualTo(new AccountBalance(account.id(), eur("51.19"), eur("71.19"), eur("20.00")));
            assertThat(outbox.events(invoice.id())).extracting(OutboxEvent::eventType).containsExactly("invoice.issued");
        }

        @Test
        @DisplayName("the payment that reaches the total settles the invoice and writes invoice.paid")
        void settles() {
            pay("k-1", "20.00");
            PaymentResult last = pay("k-2", "51.19");

            assertThat(last.invoice().status()).isEqualTo(InvoiceStatus.PAID);
            assertThat(last.invoice().paidAt()).isNotNull();
            assertThat(ledger.balance(account.id()).receivable()).isEqualTo(eur("0.00"));
            assertThat(outbox.events(invoice.id())).extracting(OutboxEvent::eventType)
                    .containsExactly("invoice.issued", "invoice.paid");
            assertThat(payments.payments(invoice.id())).hasSize(2);
        }

        @Test
        @DisplayName("overpayment is rejected with the outstanding amount, and nothing is written")
        void overpayment() {
            pay("k-1", "70.00");

            assertThatThrownBy(() -> pay("k-2", "1.20"))
                    .isInstanceOf(ConflictException.class)
                    .satisfies(e -> {
                        assertThat(((ConflictException) e).code()).isEqualTo("OVERPAYMENT");
                        assertThat(((ConflictException) e).properties()).containsEntry("outstanding", "1.19");
                    });
            assertThat(count("payments")).isEqualTo(1);
        }

        @Test
        @DisplayName("only ISSUED invoices take payments")
        void notPayable() {
            pay("k-1", "71.19");

            assertThatThrownBy(() -> pay("k-2", "1.00"))
                    .satisfies(e -> assertThat(((ConflictException) e).code()).isEqualTo("INVOICE_NOT_PAYABLE"));

            Invoice draft = billing.run(account.id(),
                    new BillingPeriod(LocalDate.parse("2026-02-01"), LocalDate.parse("2026-03-01"))).invoice();
            assertThatThrownBy(() -> payments.record(draft.id(), "k-3", eur("1.00")))
                    .satisfies(e -> assertThat(((ConflictException) e).code()).isEqualTo("INVOICE_NOT_PAYABLE"));
        }

        @Test
        @DisplayName("an invoice with payments cannot be voided: refunds are out of scope")
        void noVoidAfterPayment() {
            pay("k-1", "10.00");

            assertThatThrownBy(() -> billing.voidInvoice(invoice.id()))
                    .satisfies(e -> assertThat(((ConflictException) e).code()).isEqualTo("INVOICE_HAS_PAYMENTS"));
        }

        @Test
        @DisplayName("wrong currency or too many decimals are refused")
        void malformedAmounts() {
            assertThatThrownBy(() -> payments.record(invoice.id(), "k-1", Money.of("10", "JPY")))
                    .isInstanceOf(CurrencyMismatchException.class);
            assertThatThrownBy(() -> pay("k-1", "10.001")).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("idempotency keys")
    class Idempotency {

        @Test
        @DisplayName("a replay returns the original payment and posts nothing")
        void replay() {
            PaymentResult first = pay("k-1", "20.00");
            PaymentResult again = pay("k-1", "20.00");

            assertThat(again.replayed()).isTrue();
            assertThat(again.payment()).isEqualTo(first.payment());
            assertThat(count("payments")).isEqualTo(1);
            assertThat(ledger.balance(account.id()).cash()).isEqualTo(eur("20.00"));
        }

        @Test
        @DisplayName("a replay still answers after the invoice is settled")
        void replayAfterSettlement() {
            PaymentResult settling = pay("k-1", "71.19");

            assertThat(pay("k-1", "71.19").payment()).isEqualTo(settling.payment());
        }

        @Test
        @DisplayName("the same key with another amount, or for another invoice, is a conflict")
        void reuse() {
            pay("k-1", "20.00");

            assertThatThrownBy(() -> pay("k-1", "21.00")).isInstanceOf(IdempotencyConflictException.class);
            Invoice other = billing.issue(billing.run(account.id(),
                    new BillingPeriod(LocalDate.parse("2026-02-01"), LocalDate.parse("2026-03-01"))).invoice().id());
            assertThatThrownBy(() -> payments.record(other.id(), "k-1", eur("20.00")))
                    .isInstanceOf(IdempotencyConflictException.class);
        }

        @Test
        @DisplayName("8 concurrent requests with one key make one payment")
        void concurrentSameKey() throws Exception {
            List<Callable<PaymentResult>> requests = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                requests.add(() -> pay("same-key", "30.00"));
            }

            List<Object> outcomes = race(requests);

            assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(PaymentResult.class));
            assertThat(outcomes).filteredOn(o -> !((PaymentResult) o).replayed()).hasSize(1);
            assertThat(count("payments")).isEqualTo(1);
            assertThat(billing.get(invoice.id()).amountPaid()).isEqualTo(eur("30.00"));
        }
    }

    @Test
    @DisplayName("10 concurrent payments of 10.00 on 71.19: exactly 7 are accepted, never more than the total")
    void concurrentPaymentsNeverOverpay() throws Exception {
        List<Callable<PaymentResult>> requests = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String key = "k-" + i;
            requests.add(() -> pay(key, "10.00"));
        }

        List<Object> outcomes = race(requests);

        assertThat(outcomes).filteredOn(o -> o instanceof PaymentResult).hasSize(7);
        assertThat(outcomes).filteredOn(o -> o instanceof ConflictException c && c.code().equals("OVERPAYMENT")).hasSize(3);
        assertThat(billing.get(invoice.id()).amountPaid()).isEqualTo(eur("70.00"));
        assertThat(ledger.balance(account.id()).cash()).isEqualTo(eur("70.00"));
    }

    @Nested
    @DisplayName("the database keeps payments and invoices in step")
    class DatabaseInvariants {

        @Test
        @DisplayName("amount_paid must equal the sum of the payments, checked at commit")
        void amountPaidIsSumOfPayments() {
            assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(s ->
                    jdbc.update("UPDATE invoices SET amount_paid = 5 WHERE id = ?", invoice.id())))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoice_amount_paid_is_sum_of_payments"));
        }

        @Test
        @DisplayName("more than the total cannot be recorded as paid")
        void neverAboveTotal() {
            assertThatThrownBy(() -> jdbc.update("UPDATE invoices SET amount_paid = 100 WHERE id = ?", invoice.id()))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoices_paid_within_total"));
        }

        @Test
        @DisplayName("payments are append-only")
        void appendOnly() {
            pay("k-1", "1.00");

            assertThatThrownBy(() -> jdbc.update("UPDATE payments SET amount = 2"))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("payments_append_only"));
        }
    }
}
