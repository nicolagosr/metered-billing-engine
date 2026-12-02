package dev.meteredbilling.billing;

import dev.meteredbilling.shared.ConflictException;
import java.util.Map;
import java.util.UUID;

public class PeriodOverlapsException extends ConflictException {

    public PeriodOverlapsException(BillingPeriod requested, Invoice existing) {
        super("PERIOD_OVERLAPS", "period " + requested.start() + " – " + requested.end() + " overlaps invoice "
                + existing.id() + " for " + existing.period().start() + " – " + existing.period().end(),
                Map.of("invoiceId", existing.id().toString()));
    }
}
