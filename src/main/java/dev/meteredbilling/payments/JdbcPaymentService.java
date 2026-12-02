package dev.meteredbilling.payments;

import dev.meteredbilling.billing.BillingService;
import dev.meteredbilling.billing.Invoice;
import dev.meteredbilling.billing.InvoiceStatus;
import dev.meteredbilling.ledger.Ledger;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.IdempotencyConflictException;
import dev.meteredbilling.shared.Timestamps;
import dev.meteredbilling.shared.money.CurrencyMismatchException;
import dev.meteredbilling.shared.money.Money;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class JdbcPaymentService implements PaymentService {

    private static final String COLUMNS = "id, invoice_id, idempotency_key, amount, currency, received_at";

    private static final RowMapper<Payment> MAPPER = (rs, n) -> new Payment(
            rs.getObject("id", UUID.class), rs.getObject("invoice_id", UUID.class), rs.getString("idempotency_key"),
            Money.of(rs.getBigDecimal("amount"), Currency.getInstance(rs.getString("currency"))),
            Timestamps.instant(rs, "received_at"));

    private final JdbcTemplate jdbc;
    private final BillingService billing;
    private final Ledger ledger;

    JdbcPaymentService(JdbcTemplate jdbc, BillingService billing, Ledger ledger) {
        this.jdbc = jdbc;
        this.billing = billing;
        this.ledger = ledger;
    }

    @Override
    @Transactional
    public PaymentResult record(UUID invoiceId, String idempotencyKey, Money amount) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 255) {
            throw new IllegalArgumentException("an Idempotency-Key of 1 to 255 characters is required");
        }
        Invoice invoice = billing.lockForPayment(invoiceId);

        List<Payment> earlier = jdbc.query("SELECT " + COLUMNS + " FROM payments WHERE idempotency_key = ?",
                MAPPER, idempotencyKey);
        if (!earlier.isEmpty()) {
            return replay(earlier.getFirst(), invoiceId, amount, invoice);
        }

        if (!amount.currency().equals(invoice.currency())) {
            throw new CurrencyMismatchException(invoice.currency(), amount.currency());
        }
        if (invoice.status() != InvoiceStatus.ISSUED) {
            throw new ConflictException("INVOICE_NOT_PAYABLE",
                    "invoice " + invoiceId + " is " + invoice.status() + "; only ISSUED invoices take payments",
                    Map.of("status", invoice.status().name()));
        }
        Money outstanding = invoice.outstanding();
        if (amount.isGreaterThan(outstanding)) {
            throw new ConflictException("OVERPAYMENT",
                    "payment of " + amount + " exceeds the outstanding " + outstanding,
                    Map.of("outstanding", outstanding.amount().toPlainString()));
        }

        // The key is unique across invoices; a concurrent payment of another invoice under the
        // same key is the only way to lose this race, since this invoice is locked.
        List<Payment> inserted = jdbc.query("""
                INSERT INTO payments (invoice_id, idempotency_key, amount, currency)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING\s""" + COLUMNS, MAPPER,
                invoiceId, idempotencyKey, amount.amount(), amount.currency().getCurrencyCode());
        if (inserted.isEmpty()) {
            throw new IdempotencyConflictException("Idempotency-Key", idempotencyKey);
        }
        Payment payment = inserted.getFirst();
        ledger.postPaymentReceived(invoice.accountId(), invoiceId, payment.id(), amount);
        Invoice updated = billing.applyPayment(invoiceId, amount);
        return new PaymentResult(payment, updated, false);
    }

    private static PaymentResult replay(Payment earlier, UUID invoiceId, Money amount, Invoice invoice) {
        if (!earlier.invoiceId().equals(invoiceId) || !earlier.amount().equals(amount)) {
            throw new IdempotencyConflictException("Idempotency-Key", earlier.idempotencyKey());
        }
        return new PaymentResult(earlier, invoice, true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Payment> payments(UUID invoiceId) {
        billing.get(invoiceId);
        return jdbc.query("SELECT " + COLUMNS + " FROM payments WHERE invoice_id = ? ORDER BY received_at, id",
                MAPPER, invoiceId);
    }
}
