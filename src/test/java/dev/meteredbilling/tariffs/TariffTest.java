package dev.meteredbilling.tariffs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.tariffs.Tariff.Segment;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TariffTest {

    private static TariffVersion version(String from) {
        return new TariffVersion(UUID.randomUUID(), LocalDate.parse(from), BigDecimal.ONE,
                TieredPricing.flat(BigDecimal.ONE));
    }

    private static final TariffVersion JAN = version("2026-01-01");
    private static final TariffVersion MAR_15 = version("2026-03-15");

    private static final Tariff TARIFF = new Tariff(UUID.randomUUID(), "T", "t", Currency.getInstance("EUR"),
            ZoneId.of("Europe/Berlin"), List.of(MAR_15, JAN), null);

    @Test
    @DisplayName("a period inside one version is one segment")
    void oneVersion() {
        assertThat(TARIFF.segments(LocalDate.parse("2026-02-01"), LocalDate.parse("2026-03-01")))
                .containsExactly(new Segment(JAN, LocalDate.parse("2026-02-01"), LocalDate.parse("2026-03-01")));
    }

    @Test
    @DisplayName("a period across a version change splits on the effective date")
    void splitsOnChange() {
        assertThat(TARIFF.segments(LocalDate.parse("2026-03-01"), LocalDate.parse("2026-04-01"))).containsExactly(
                new Segment(JAN, LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-15")),
                new Segment(MAR_15, LocalDate.parse("2026-03-15"), LocalDate.parse("2026-04-01")));
    }

    @Test
    @DisplayName("a change on the period's end date does not touch the period")
    void changeOnEndBoundary() {
        assertThat(TARIFF.segments(LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-15")))
                .containsExactly(new Segment(JAN, LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-15")));
    }

    @Test
    void beforeTheFirstVersion() {
        assertThatThrownBy(() -> TARIFF.segments(LocalDate.parse("2025-12-31"), LocalDate.parse("2026-01-31")))
                .isInstanceOf(NoTariffInEffectException.class);
    }
}
