package dev.meteredbilling.billing;

import java.util.Set;

/**
 * DRAFT → ISSUED → PAID, and DRAFT or ISSUED → VOID. PAID and VOID are final. The same table
 * is enforced by the {@code invoices_guard} trigger.
 */
public enum InvoiceStatus {
    DRAFT, ISSUED, PAID, VOID;

    public Set<InvoiceStatus> next() {
        return switch (this) {
            case DRAFT -> Set.of(ISSUED, VOID);
            case ISSUED -> Set.of(PAID, VOID);
            case PAID, VOID -> Set.of();
        };
    }

    public boolean canBecome(InvoiceStatus target) {
        return next().contains(target);
    }
}
