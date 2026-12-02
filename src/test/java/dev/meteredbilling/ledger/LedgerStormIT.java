package dev.meteredbilling.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.accounts.Account;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.billing.BillingPeriod;
import dev.meteredbilling.billing.BillingService;
import dev.meteredbilling.billing.Invoice;
import dev.meteredbilling.billing.InvoiceStatus;
import dev.meteredbilling.payments.PaymentService;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.money.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Random issues, partial payments (with replayed keys) and voids, from eight threads at once,
 * through the real services. Whatever was accepted or refused, the books must balance and every
 * account's receivable must be exactly what its invoices say is outstanding.
 */
class LedgerStormIT extends IntegrationTest {

    @Autowired
    BillingService billing;
    @Autowired
    PaymentService payments;
    @Autowired
    Ledger ledger;

    @Test
    @DisplayName("400 concurrent random operations: trial balance zero, receivable = outstanding, per account")
    void storm() throws Exception {
        List<Account> customers = new ArrayList<>();
        List<Invoice> drafts = new ArrayList<>();
        for (int a = 0; a < 4; a++) {
            Account account = anAccount(aTariff(LocalDate.parse("2025-01-01"), "0.45", twoTiers("100", "0.28", "0.34")));
            Meter meter = aMeter(account);
            read(meter, "start", "2025-12-31T23:00:00Z", "1000");
            read(meter, "end", "2026-06-30T22:00:00Z", "" + (4000 + a * 731));
            customers.add(account);
            for (int month = 1; month <= 6; month++) {
                LocalDate start = LocalDate.of(2026, month, 1);
                drafts.add(billing.run(account.id(), new BillingPeriod(start, start.plusMonths(1))).invoice());
            }
        }

        Random random = new Random(42);
        List<Callable<Object>> operations = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            Invoice target = drafts.get(random.nextInt(drafts.size()));
            int dice = random.nextInt(10);
            String key = "key-" + random.nextInt(250);
            BigDecimal cents = BigDecimal.valueOf(1 + random.nextInt(4_000), 2);
            operations.add(switch (dice) {
                case 0, 1, 2 -> () -> billing.issue(target.id());
                case 3 -> () -> billing.voidInvoice(target.id());
                default -> () -> payments.record(target.id(), key, Money.of(cents, target.currency()));
            });
        }

        List<Object> outcomes = new ArrayList<>();
        for (int chunk = 0; chunk < operations.size(); chunk += 8) {
            outcomes.addAll(race(operations.subList(chunk, chunk + 8)));
        }

        assertThat(outcomes).as("only business refusals, no deadlocks or invariant violations")
                .allSatisfy(o -> assertThat(o).satisfiesAnyOf(
                        x -> assertThat(x).isNotInstanceOf(Exception.class),
                        x -> assertThat(x).isInstanceOf(ConflictException.class)));
        assertThat(outcomes).as("the storm did real work").filteredOn(o -> !(o instanceof Exception)).hasSizeGreaterThan(50);

        assertThat(ledger.trialBalance().currencies()).allSatisfy(c -> assertThat(c.balanced()).isTrue());
        for (Account customer : customers) {
            Money owed = Money.sum(billing.invoices(customer.id()).stream().map(Invoice::outstanding).toList(),
                    customer.currency());
            AccountBalance balance = ledger.balance(customer.id());
            assertThat(balance.receivable()).isEqualTo(owed);
            assertThat(balance.receivable()).isEqualTo(balance.revenue().minus(balance.cash()));
            Money paidOnLiveInvoices = Money.sum(billing.invoices(customer.id()).stream()
                    .filter(i -> i.status() == InvoiceStatus.ISSUED || i.status() == InvoiceStatus.PAID)
                    .map(Invoice::amountPaid).toList(), customer.currency());
            assertThat(balance.cash()).isEqualTo(paidOnLiveInvoices);
        }
        Integer orphanPayments = jdbc.queryForObject("""
                SELECT count(*) FROM payments p
                 WHERE NOT EXISTS (SELECT 1 FROM journal_entries e WHERE e.payment_id = p.id)
                """, Integer.class);
        assertThat(orphanPayments).as("every payment is in the ledger").isZero();
    }
}
