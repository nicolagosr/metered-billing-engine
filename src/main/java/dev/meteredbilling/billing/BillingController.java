package dev.meteredbilling.billing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class BillingController {

    record BillingRunRequest(@NotNull LocalDate periodStart, @NotNull LocalDate periodEnd) {
    }

    private final BillingService billing;

    BillingController(BillingService billing) {
        this.billing = billing;
    }

    /** 201 with a new DRAFT invoice, or 200 with the one that already exists for this period. */
    @PostMapping("/accounts/{accountId}/invoices")
    ResponseEntity<Invoice> run(@PathVariable UUID accountId, @Valid @RequestBody BillingRunRequest request) {
        BillingRun run = billing.run(accountId, new BillingPeriod(request.periodStart(), request.periodEnd()));
        if (!run.created()) {
            return ResponseEntity.ok(run.invoice());
        }
        return ResponseEntity.created(URI.create("/api/v1/invoices/" + run.invoice().id())).body(run.invoice());
    }

    @GetMapping("/accounts/{accountId}/invoices")
    List<Invoice> invoices(@PathVariable UUID accountId) {
        return billing.invoices(accountId);
    }

    @GetMapping("/invoices/{invoiceId}")
    Invoice get(@PathVariable UUID invoiceId) {
        return billing.get(invoiceId);
    }

    @PostMapping("/invoices/{invoiceId}/issue")
    Invoice issue(@PathVariable UUID invoiceId) {
        return billing.issue(invoiceId);
    }

    @PostMapping("/invoices/{invoiceId}/void")
    Invoice voidInvoice(@PathVariable UUID invoiceId) {
        return billing.voidInvoice(invoiceId);
    }
}
