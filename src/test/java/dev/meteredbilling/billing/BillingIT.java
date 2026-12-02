package dev.meteredbilling.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.accounts.Account;
import dev.meteredbilling.accounts.AccountNotFoundException;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.consumption.ReadingsIncompleteException;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.Constraints;
import dev.meteredbilling.shared.money.Money;
import dev.meteredbilling.tariffs.NewTariffVersion;
import dev.meteredbilling.tariffs.NoTariffInEffectException;
import dev.meteredbilling.tariffs.Tariff;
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

class BillingIT extends IntegrationTest {

    static final BillingPeriod JANUARY = new BillingPeriod(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-02-01"));

    @Autowired
    BillingService billing;
    @Autowired
    PlatformTransactionManager transactions;

    private Tariff tariff;
    private Account account;
    private Meter meter;

    @BeforeEach
    void setUp() {
        tariff = aTariff(LocalDate.parse("2025-01-01"), "0.45", twoTiers("100", "0.28", "0.34"));
        account = anAccount(tariff);
        meter = aMeter(account);
        // Berlin midnight is 23:00 UTC the day before: 186 kWh over January, local time.
        read(meter, "jan", "2025-12-31T23:00:00Z", "1000");
        read(meter, "feb", "2026-01-31T23:00:00Z", "1186");
    }

    @Test
    @DisplayName("a billing run prices the period from the stored readings and the tariff")
    void run() {
        BillingRun run = billing.run(account.id(), JANUARY);

        Invoice invoice = run.invoice();
        assertThat(run.created()).isTrue();
        assertThat(invoice.status()).isEqualTo(InvoiceStatus.DRAFT);
        assertThat(invoice.lines()).extracting(InvoiceLine::amount).containsExactly(
                Money.of("28.00", "EUR"), Money.of("29.24", "EUR"), Money.of("13.95", "EUR"));
        assertThat(invoice.total()).isEqualTo(Money.of("71.19", "EUR"));
        assertThat(billing.get(invoice.id())).isEqualTo(invoice);
    }

    @Nested
    @DisplayName("one invoice per account and period")
    class OnePerPeriod {

        @Test
        @DisplayName("running the same period again returns the same invoice")
        void idempotent() {
            Invoice first = billing.run(account.id(), JANUARY).invoice();
            BillingRun again = billing.run(account.id(), JANUARY);

            assertThat(again.created()).isFalse();
            assertThat(again.invoice()).isEqualTo(first);
        }

        @Test
        @DisplayName("an overlapping, different period is refused")
        void overlapping() {
            billing.run(account.id(), JANUARY);

            assertThatThrownBy(() -> billing.run(account.id(),
                    new BillingPeriod(LocalDate.parse("2026-01-15"), LocalDate.parse("2026-02-01"))))
                    .isInstanceOf(PeriodOverlapsException.class);
        }

        @Test
        @DisplayName("16 concurrent runs for the same period create exactly one invoice")
        void concurrentSamePeriod() throws Exception {
            List<Callable<BillingRun>> runs = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                runs.add(() -> billing.run(account.id(), JANUARY));
            }

            List<Object> outcomes = race(runs);

            assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(BillingRun.class));
            assertThat(outcomes).filteredOn(o -> ((BillingRun) o).created()).hasSize(1);
            assertThat(outcomes).map(o -> ((BillingRun) o).invoice().id()).containsOnly(
                    ((BillingRun) outcomes.getFirst()).invoice().id());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM invoices", Integer.class)).isEqualTo(1);
        }

        @Test
        @DisplayName("concurrent runs for overlapping periods: one wins, the others are refused")
        void concurrentOverlapping() throws Exception {
            List<Callable<BillingRun>> runs = new ArrayList<>();
            for (int day = 1; day <= 8; day++) {
                BillingPeriod period = new BillingPeriod(LocalDate.parse("2026-01-01").plusDays(day),
                        LocalDate.parse("2026-01-20").plusDays(day));
                runs.add(() -> billing.run(account.id(), period));
            }

            List<Object> outcomes = race(runs);

            assertThat(outcomes).filteredOn(o -> o instanceof BillingRun).hasSize(1);
            assertThat(outcomes).filteredOn(o -> o instanceof PeriodOverlapsException).hasSize(7);
        }

        @Test
        @DisplayName("without the service, the exclusion constraint still refuses an overlapping invoice")
        void exclusionConstraint() {
            billing.run(account.id(), JANUARY);

            assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(s -> jdbc.update("""
                    INSERT INTO invoices (account_id, period_start, period_end, currency, total)
                    VALUES (?, '2026-01-31', '2026-02-28', 'EUR', 0)
                    """, account.id())))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoices_no_overlap"));
        }

        @Test
        @DisplayName("voiding an invoice frees its period for a new run")
        void voidFreesThePeriod() {
            Invoice first = billing.run(account.id(), JANUARY).invoice();
            billing.voidInvoice(first.id());

            BillingRun rerun = billing.run(account.id(), JANUARY);

            assertThat(rerun.created()).isTrue();
            assertThat(rerun.invoice().id()).isNotEqualTo(first.id());
        }
    }

    @Nested
    @DisplayName("refusals")
    class Refusals {

        @Test
        @DisplayName("a period not yet covered by readings is not billed, and nothing is written")
        void incomplete() {
            assertThatThrownBy(() -> billing.run(account.id(),
                    new BillingPeriod(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-03-01"))))
                    .isInstanceOf(ReadingsIncompleteException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM invoices", Integer.class)).isZero();
        }

        @Test
        @DisplayName("a period before the tariff's first version is not billed")
        void beforeTariff() {
            assertThatThrownBy(() -> billing.run(account.id(),
                    new BillingPeriod(LocalDate.parse("2024-12-01"), LocalDate.parse("2025-01-01"))))
                    .isInstanceOf(NoTariffInEffectException.class);
        }
    }

    @Nested
    @DisplayName("the database keeps invoices consistent")
    class DatabaseInvariants {

        @Test
        @DisplayName("an invoice whose total is not the sum of its lines cannot be committed")
        void totalIsSumOfLines() {
            assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(s -> jdbc.update("""
                    INSERT INTO invoices (account_id, period_start, period_end, currency, total)
                    VALUES (?, '2026-03-01', '2026-04-01', 'EUR', 10.00)
                    """, account.id())))
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("invoice_total_is_sum_of_lines"));
        }

        @Test
        @DisplayName("a tariff version cannot start inside a period that has been invoiced")
        void tariffHistoryIsFrozen() {
            billing.run(account.id(), JANUARY);
            NewTariffVersion insideJanuary = new NewTariffVersion(LocalDate.parse("2026-01-20"), dec("0.50"),
                    twoTiers("100", "0.30", "0.40"));

            assertThatThrownBy(() -> tariffs.addVersion(tariff.id(), insideJanuary))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .satisfies(e -> assertThat(Constraints.violated(e)).contains("tariff_version_after_invoiced_periods"));

            NewTariffVersion fromFebruary = new NewTariffVersion(LocalDate.parse("2026-02-01"), dec("0.50"),
                    twoTiers("100", "0.30", "0.40"));
            assertThat(tariffs.addVersion(tariff.id(), fromFebruary).versions()).hasSize(2);
        }

        @Test
        @DisplayName("an account's invoices are in its currency")
        void currency() {
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO invoices (account_id, period_start, period_end, currency, total)
                    VALUES (?, '2026-03-01', '2026-04-01', 'USD', 0)
                    """, account.id()))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    void unknownAccount() {
        assertThatThrownBy(() -> billing.run(UUID.randomUUID(), JANUARY))
                .isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    @DisplayName("PERIOD_OVERLAPS names the invoice in the way")
    void overlapNamesTheInvoice() {
        Invoice first = billing.run(account.id(), JANUARY).invoice();

        assertThatThrownBy(() -> billing.run(account.id(),
                new BillingPeriod(LocalDate.parse("2025-12-15"), LocalDate.parse("2026-01-02"))))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).properties()).containsEntry("invoiceId", first.id().toString()));
    }
}
