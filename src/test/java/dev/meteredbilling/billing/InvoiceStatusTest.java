package dev.meteredbilling.billing;

import static dev.meteredbilling.billing.InvoiceStatus.DRAFT;
import static dev.meteredbilling.billing.InvoiceStatus.ISSUED;
import static dev.meteredbilling.billing.InvoiceStatus.PAID;
import static dev.meteredbilling.billing.InvoiceStatus.VOID;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class InvoiceStatusTest {

    @ParameterizedTest(name = "{0} -> {1}: {2}")
    @CsvSource({
            "DRAFT, DRAFT, false", "DRAFT, ISSUED, true", "DRAFT, PAID, false", "DRAFT, VOID, true",
            "ISSUED, DRAFT, false", "ISSUED, ISSUED, false", "ISSUED, PAID, true", "ISSUED, VOID, true",
            "PAID, DRAFT, false", "PAID, ISSUED, false", "PAID, PAID, false", "PAID, VOID, false",
            "VOID, DRAFT, false", "VOID, ISSUED, false", "VOID, PAID, false", "VOID, VOID, false"})
    void transitionTable(InvoiceStatus from, InvoiceStatus to, boolean allowed) {
        assertThat(from.canBecome(to)).isEqualTo(allowed);
    }

    @Test
    void finalStates() {
        assertThat(PAID.next()).isEmpty();
        assertThat(VOID.next()).isEmpty();
        assertThat(DRAFT.next()).containsExactlyInAnyOrder(ISSUED, VOID);
    }
}
