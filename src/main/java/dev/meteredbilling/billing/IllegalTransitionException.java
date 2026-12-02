package dev.meteredbilling.billing;

import dev.meteredbilling.shared.ConflictException;
import java.util.Map;
import java.util.UUID;

public class IllegalTransitionException extends ConflictException {

    public IllegalTransitionException(UUID invoiceId, InvoiceStatus from, InvoiceStatus to) {
        super("ILLEGAL_TRANSITION", "invoice " + invoiceId + " cannot go from " + from + " to " + to,
                Map.of("status", from.name()));
    }
}
