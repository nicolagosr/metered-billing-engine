package dev.meteredbilling.payments;

import dev.meteredbilling.shared.money.Money;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/invoices/{invoiceId}/payments")
class PaymentController {

    private final PaymentService payments;

    PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    /** 201 for a new payment, 200 with the original for a replayed {@code Idempotency-Key}. */
    @PostMapping
    ResponseEntity<PaymentResult> pay(@PathVariable UUID invoiceId,
                                      @RequestHeader("Idempotency-Key") String idempotencyKey,
                                      @Valid @RequestBody PaymentRequest request) {
        PaymentResult result = payments.record(invoiceId, idempotencyKey, Money.of(request.amount(), request.currency()));
        if (result.replayed()) {
            return ResponseEntity.ok(result);
        }
        return ResponseEntity.created(URI.create("/api/v1/invoices/" + invoiceId + "/payments/" + result.payment().id()))
                .body(result);
    }

    @GetMapping
    List<Payment> list(@PathVariable UUID invoiceId) {
        return payments.payments(invoiceId);
    }
}
