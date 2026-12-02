package dev.meteredbilling;

import dev.meteredbilling.accounts.Account;
import dev.meteredbilling.accounts.AccountService;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.accounts.NewAccount;
import dev.meteredbilling.accounts.NewMeter;
import dev.meteredbilling.readings.IngestionResult;
import dev.meteredbilling.readings.ReadingIngestion;
import dev.meteredbilling.readings.ReadingSubmission;
import dev.meteredbilling.tariffs.DailyWindow;
import dev.meteredbilling.tariffs.EnergyPricing;
import dev.meteredbilling.tariffs.NewTariff;
import dev.meteredbilling.tariffs.NewTariffVersion;
import dev.meteredbilling.tariffs.Tariff;
import dev.meteredbilling.tariffs.TariffService;
import dev.meteredbilling.tariffs.TieredPricing;
import dev.meteredbilling.tariffs.TimeOfUsePricing;
import dev.meteredbilling.tariffs.TimeOfUsePricing.TouBand;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Base for every integration test. One Spring context and one container for the whole
 * suite; isolation comes from truncating every table, not from rolled-back transactions,
 * because the concurrency tests need real commits from several connections and the deferred
 * ledger constraints only fire at commit.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "billing.outbox.relay.enabled=false")
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

    protected static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    protected static final Currency EUR = Currency.getInstance("EUR");

    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected TariffService tariffs;
    @Autowired
    protected AccountService accounts;
    @Autowired
    protected ReadingIngestion readings;

    @BeforeEach
    void cleanDatabase() {
        List<String> tables = jdbc.queryForList("""
                SELECT quote_ident(tablename) FROM pg_tables
                 WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'
                """, String.class);
        if (!tables.isEmpty()) {
            jdbc.execute("TRUNCATE " + String.join(", ", tables) + " CASCADE");
        }
    }

    protected static BigDecimal dec(String value) {
        return new BigDecimal(value);
    }

    protected static TieredPricing twoTiers(String upTo, String first, String rest) {
        return new TieredPricing(List.of(
                new TieredPricing.Tier(dec(upTo), dec(first)),
                new TieredPricing.Tier(null, dec(rest))));
    }

    /** PEAK 07:00–22:00 local time, OFF_PEAK 22:00–07:00. */
    protected static TimeOfUsePricing peakOffPeak(String peak, String offPeak) {
        return new TimeOfUsePricing(List.of(
                new TouBand("PEAK", dec(peak), List.of(new DailyWindow(LocalTime.of(7, 0), LocalTime.of(22, 0)))),
                new TouBand("OFF_PEAK", dec(offPeak), List.of(new DailyWindow(LocalTime.of(22, 0), LocalTime.of(7, 0))))));
    }

    protected Tariff aTariff(LocalDate effectiveFrom, String standingPerDay, EnergyPricing energy) {
        return tariffs.create(new NewTariff("T-" + UUID.randomUUID(), "test tariff", EUR, BERLIN,
                new NewTariffVersion(effectiveFrom, dec(standingPerDay), energy)));
    }

    protected Account anAccount(Tariff tariff) {
        return accounts.open(new NewAccount("Account " + UUID.randomUUID(), tariff.id()));
    }

    protected Meter aMeter(Account account) {
        return accounts.addMeter(account.id(), new NewMeter("M-" + UUID.randomUUID()));
    }

    /** A meter on a flat 0.30 EUR/kWh tariff effective from 2026-01-01. */
    protected Meter aMeter() {
        Tariff tariff = aTariff(LocalDate.parse("2026-01-01"), "0", twoTiers("100", "0.30", "0.30"));
        return aMeter(anAccount(tariff));
    }

    protected static OffsetDateTime at(String isoInstant) {
        return OffsetDateTime.parse(isoInstant).withOffsetSameInstant(ZoneOffset.UTC);
    }

    protected IngestionResult read(Meter meter, String deviceId, String isoInstant, String value) {
        return readings.ingest(meter.id(), new ReadingSubmission(deviceId, at(isoInstant), dec(value)));
    }

    private static final AtomicInteger INVOICE_ROWS = new AtomicInteger();

    /**
     * A bare DRAFT invoice row with no lines (total 0), for tests of the ledger and outbox that
     * need an invoice to point at but not a priced one. Each gets its own one-day period.
     */
    protected UUID aDraftInvoiceRow(Account account) {
        LocalDate day = LocalDate.parse("2000-01-01").plusDays(INVOICE_ROWS.incrementAndGet());
        return jdbc.queryForObject("""
                INSERT INTO invoices (account_id, period_start, period_end, currency, total)
                VALUES (?, ?, ?, ?, 0) RETURNING id
                """, UUID.class, account.id(), day, day.plusDays(1), account.currency().getCurrencyCode());
    }

    /**
     * Runs every task at once, released together by a latch so they really contend, and
     * returns their outcomes (a value or the exception) in submission order.
     */
    protected static <T> List<Object> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = tasks.stream().map(task -> pool.submit(() -> {
                start.await();
                try {
                    return (Object) task.call();
                } catch (Exception e) {
                    return e;
                }
            })).toList();
            start.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> f : futures) {
                outcomes.add(f.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }
}
