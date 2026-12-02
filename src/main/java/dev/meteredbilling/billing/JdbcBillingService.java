package dev.meteredbilling.billing;

import dev.meteredbilling.accounts.Account;
import dev.meteredbilling.accounts.AccountService;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.consumption.ConsumptionService;
import dev.meteredbilling.consumption.CumulativeRegister;
import dev.meteredbilling.ledger.Ledger;
import dev.meteredbilling.outbox.Outbox;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.Timestamps;
import dev.meteredbilling.shared.money.Money;
import dev.meteredbilling.tariffs.Tariff;
import dev.meteredbilling.tariffs.TariffService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class JdbcBillingService implements BillingService {

    private static final String INVOICE_COLUMNS = """
            id, account_id, period_start, period_end, status, currency, total, amount_paid,
            created_at, issued_at, paid_at, voided_at""";

    private final JdbcTemplate jdbc;
    private final AccountService accounts;
    private final TariffService tariffs;
    private final ConsumptionService consumption;
    private final Ledger ledger;
    private final Outbox outbox;

    JdbcBillingService(JdbcTemplate jdbc, AccountService accounts, TariffService tariffs,
                       ConsumptionService consumption, Ledger ledger, Outbox outbox) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.tariffs = tariffs;
        this.consumption = consumption;
        this.ledger = ledger;
        this.outbox = outbox;
    }

    @Override
    @Transactional
    public BillingRun run(UUID accountId, BillingPeriod period) {
        // Serialises billing runs of this account: a concurrent run for the same period waits
        // here, then finds the invoice the first one committed.
        Account account = accounts.lockForBilling(accountId);

        List<Invoice> overlapping = query("""
                WHERE account_id = ? AND status <> 'VOID'
                  AND daterange(period_start, period_end) && daterange(?, ?)
                """, accountId, period.start(), period.end());
        if (!overlapping.isEmpty()) {
            Invoice existing = overlapping.getFirst();
            if (existing.period().equals(period)) {
                return new BillingRun(existing, false);
            }
            throw new PeriodOverlapsException(period, existing);
        }

        // FOR SHARE: no tariff version can be added until this invoice is committed.
        Tariff tariff = tariffs.getForBilling(account.tariffId());
        ZoneId zone = tariff.timeZone();
        Instant from = period.start().atStartOfDay(zone).toInstant();
        Instant to = period.end().atStartOfDay(zone).toInstant();
        List<CumulativeRegister> registers = new ArrayList<>();
        for (Meter meter : account.meters()) {
            registers.add(consumption.register(meter.id(), from, to));
        }

        List<InvoiceLine> lines = InvoiceCalculator.calculate(tariff, period, registers);
        Money total = InvoiceCalculator.total(lines, tariff);

        UUID invoiceId = jdbc.queryForObject("""
                INSERT INTO invoices (account_id, period_start, period_end, currency, total)
                VALUES (?, ?, ?, ?, ?)
                RETURNING id
                """, UUID.class, accountId, period.start(), period.end(), account.currency().getCurrencyCode(),
                total.amount());
        for (InvoiceLine line : lines) {
            jdbc.update("""
                    INSERT INTO invoice_lines (invoice_id, position, kind, description, tariff_version_id, band,
                                               segment_start, segment_end, quantity, unit, unit_price, amount)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, invoiceId, line.position(), line.kind().name(), line.description(), line.tariffVersionId(),
                    line.band(), line.segmentStart(), line.segmentEnd(), line.quantity(), line.unit(),
                    line.unitPrice(), line.amount().amount());
        }
        return new BillingRun(get(invoiceId), true);
    }

    @Override
    @Transactional(readOnly = true)
    public Invoice get(UUID invoiceId) {
        List<Invoice> found = query("WHERE id = ?", invoiceId);
        if (found.isEmpty()) {
            throw new InvoiceNotFoundException(invoiceId);
        }
        return found.getFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Invoice> invoices(UUID accountId) {
        accounts.get(accountId);
        return query("WHERE account_id = ? ORDER BY period_start, created_at", accountId);
    }

    @Override
    @Transactional
    public Invoice issue(UUID invoiceId) {
        Invoice invoice = lockForPayment(invoiceId);
        requireTransition(invoice, InvoiceStatus.ISSUED);
        if (invoice.total().isZero()) {
            throw new ConflictException("ZERO_TOTAL", "invoice " + invoiceId + " has nothing to bill; void the draft");
        }
        jdbc.update("UPDATE invoices SET status = 'ISSUED', issued_at = now() WHERE id = ?", invoiceId);
        ledger.postInvoiceIssued(invoice.accountId(), invoiceId, invoice.total());
        Invoice issued = get(invoiceId);
        outbox.append("invoice.issued", "invoice", invoiceId, InvoiceEvent.of(issued));
        return issued;
    }

    @Override
    @Transactional
    public Invoice voidInvoice(UUID invoiceId) {
        Invoice invoice = lockForPayment(invoiceId);
        requireTransition(invoice, InvoiceStatus.VOID);
        if (!invoice.amountPaid().isZero()) {
            throw new ConflictException("INVOICE_HAS_PAYMENTS",
                    "invoice " + invoiceId + " has payments of " + invoice.amountPaid() + "; refunds are not supported");
        }
        jdbc.update("UPDATE invoices SET status = 'VOID', voided_at = now() WHERE id = ?", invoiceId);
        Invoice voided = get(invoiceId);
        if (invoice.status() == InvoiceStatus.ISSUED) {
            // A draft was never announced or posted, so voiding it needs neither.
            ledger.postInvoiceVoided(invoice.accountId(), invoiceId, invoice.total());
            outbox.append("invoice.voided", "invoice", invoiceId, InvoiceEvent.of(voided));
        }
        return voided;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Invoice lockForPayment(UUID invoiceId) {
        List<UUID> locked = jdbc.queryForList("SELECT id FROM invoices WHERE id = ? FOR UPDATE", UUID.class, invoiceId);
        if (locked.isEmpty()) {
            throw new InvoiceNotFoundException(invoiceId);
        }
        return get(invoiceId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Invoice applyPayment(UUID invoiceId, Money amount) {
        Invoice invoice = get(invoiceId);
        Money paid = invoice.amountPaid().plus(amount);
        boolean settled = paid.equals(invoice.total());
        jdbc.update("""
                UPDATE invoices
                   SET amount_paid = ?,
                       status = CASE WHEN ? THEN 'PAID' ELSE status END,
                       paid_at = CASE WHEN ? THEN now() ELSE paid_at END
                 WHERE id = ?
                """, paid.amount(), settled, settled, invoiceId);
        Invoice updated = get(invoiceId);
        if (settled) {
            outbox.append("invoice.paid", "invoice", invoiceId, InvoiceEvent.of(updated));
        }
        return updated;
    }

    private static void requireTransition(Invoice invoice, InvoiceStatus target) {
        if (!invoice.status().canBecome(target)) {
            throw new IllegalTransitionException(invoice.id(), invoice.status(), target);
        }
    }

    private List<Invoice> query(String where, Object... args) {
        record Header(UUID id, UUID accountId, BillingPeriod period, InvoiceStatus status, Currency currency,
                      Money total, Money amountPaid, Instant createdAt, Instant issuedAt, Instant paidAt,
                      Instant voidedAt) {
        }
        RowMapper<Header> mapper = (rs, n) -> {
            Currency currency = Currency.getInstance(rs.getString("currency"));
            return new Header(rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class),
                    new BillingPeriod(rs.getObject("period_start", LocalDate.class),
                            rs.getObject("period_end", LocalDate.class)),
                    InvoiceStatus.valueOf(rs.getString("status")), currency,
                    Money.of(rs.getBigDecimal("total"), currency), Money.of(rs.getBigDecimal("amount_paid"), currency),
                    Timestamps.instant(rs, "created_at"), Timestamps.instant(rs, "issued_at"),
                    Timestamps.instant(rs, "paid_at"), Timestamps.instant(rs, "voided_at"));
        };
        List<Header> headers = jdbc.query("SELECT " + INVOICE_COLUMNS + " FROM invoices " + where, mapper, args);
        if (headers.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<InvoiceLine>> lines = new LinkedHashMap<>();
        Map<UUID, Currency> currencies = new LinkedHashMap<>();
        headers.forEach(h -> {
            lines.put(h.id(), new ArrayList<>());
            currencies.put(h.id(), h.currency());
        });
        jdbc.query("""
                SELECT invoice_id, position, kind, description, tariff_version_id, band, segment_start, segment_end,
                       quantity, unit, unit_price, amount
                  FROM invoice_lines
                 WHERE invoice_id = ANY (?)
                 ORDER BY invoice_id, position
                """, rs -> {
            UUID invoiceId = rs.getObject("invoice_id", UUID.class);
            lines.get(invoiceId).add(new InvoiceLine(rs.getInt("position"),
                    InvoiceLine.Kind.valueOf(rs.getString("kind")), rs.getString("description"),
                    rs.getObject("tariff_version_id", UUID.class), rs.getString("band"),
                    rs.getObject("segment_start", LocalDate.class), rs.getObject("segment_end", LocalDate.class),
                    rs.getBigDecimal("quantity"), rs.getString("unit"), rs.getBigDecimal("unit_price"),
                    Money.of(rs.getBigDecimal("amount"), currencies.get(invoiceId))));
        }, (Object) lines.keySet().toArray(UUID[]::new));
        return headers.stream().map(h -> new Invoice(h.id(), h.accountId(), h.period(), h.status(), h.currency(),
                h.total(), h.amountPaid(), lines.get(h.id()), h.createdAt(), h.issuedAt(), h.paidAt(), h.voidedAt()))
                .toList();
    }
}
