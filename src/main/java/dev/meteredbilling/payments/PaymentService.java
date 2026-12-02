package dev.meteredbilling.payments;

import dev.meteredbilling.shared.money.Money;
import java.util.List;
import java.util.UUID;

public interface PaymentService {

    /**
     * Records a payment against an ISSUED invoice, under the client's idempotency key. The
     * invoice row is locked for the duration, so concurrent payments of one invoice are applied
     * one at a time and can never add up to more than its total.
     *
     * <ul>
     *   <li>Same key, same invoice and amount: the stored payment is returned, nothing is written.</li>
     *   <li>Same key, anything different: {@code IDEMPOTENCY_CONFLICT}.</li>
     *   <li>More than the outstanding amount: {@code OVERPAYMENT}, nothing is written (ADR 003).</li>
     *   <li>Exactly the outstanding amount: the invoice becomes PAID and {@code invoice.paid} is written.</li>
     * </ul>
     */
    PaymentResult record(UUID invoiceId, String idempotencyKey, Money amount);

    List<Payment> payments(UUID invoiceId);
}
