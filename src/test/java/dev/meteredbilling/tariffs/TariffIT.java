package dev.meteredbilling.tariffs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.Constraints;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class TariffIT extends IntegrationTest {

    private static final LocalDate JAN_1 = LocalDate.parse("2026-01-01");

    @Test
    @DisplayName("both pricing models survive a round trip through the database")
    void roundTrip() {
        Tariff tiered = aTariff(JAN_1, "0.45", twoTiers("100", "0.28", "0.34"));
        Tariff tou = aTariff(JAN_1, "0.45", peakOffPeak("0.38", "0.22"));

        assertThat(tariffs.get(tiered.id()).versions().getFirst().energy()).isEqualTo(twoTiers("100", "0.28", "0.34"));
        assertThat(tariffs.get(tou.id()).versions().getFirst().energy()).isEqualTo(peakOffPeak("0.38", "0.22"));
        assertThat(tariffs.get(tou.id()).timeZone()).isEqualTo(BERLIN);
    }

    @Test
    @DisplayName("versions are append-only: a new one must start after the latest")
    void appendOnly() {
        Tariff tariff = aTariff(JAN_1, "0.45", twoTiers("100", "0.28", "0.34"));

        Tariff updated = tariffs.addVersion(tariff.id(),
                new NewTariffVersion(LocalDate.parse("2026-03-15"), dec("0.50"), peakOffPeak("0.40", "0.20")));
        assertThat(updated.versions()).extracting(TariffVersion::effectiveFrom)
                .containsExactly(JAN_1, LocalDate.parse("2026-03-15"));

        assertThatThrownBy(() -> tariffs.addVersion(tariff.id(),
                new NewTariffVersion(LocalDate.parse("2026-02-01"), dec("0.50"), peakOffPeak("0.40", "0.20"))))
                .isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).code()).isEqualTo("VERSION_NOT_AFTER_LATEST");
    }

    @Test
    void codesAreUnique() {
        Tariff tariff = aTariff(JAN_1, "0.45", twoTiers("100", "0.28", "0.34"));

        assertThatThrownBy(() -> tariffs.create(new NewTariff(tariff.code(), "again", EUR, BERLIN,
                new NewTariffVersion(JAN_1, dec("0"), twoTiers("100", "0.28", "0.34")))))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void unknownTariff() {
        assertThatThrownBy(() -> tariffs.get(UUID.randomUUID())).isInstanceOf(TariffNotFoundException.class);
    }

    @Test
    @DisplayName("the database refuses to change a version, even bypassing the service")
    void versionsAreImmutableInTheDatabase() {
        Tariff tariff = aTariff(JAN_1, "0.45", twoTiers("100", "0.28", "0.34"));
        UUID versionId = tariff.versions().getFirst().id();

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE tariff_versions SET standing_charge_per_day = 0 WHERE id = ?", versionId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(e -> assertThat(Constraints.violated(e)).contains("tariff_versions_immutable"));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM tariff_tiers WHERE version_id = ?", versionId))
                .satisfies(e -> assertThat(Constraints.violated(e)).contains("tariff_versions_immutable"));
    }

    @Test
    @DisplayName("an over-precise price is rejected by the database, never silently rounded")
    void noSilentRounding() {
        Tariff tariff = aTariff(JAN_1, "0.45", twoTiers("100", "0.28", "0.34"));

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO tariff_versions (tariff_id, effective_from, standing_charge_per_day, pricing_model)
                VALUES (?, '2027-01-01', 0.1234567, 'TIERED')
                """, tariff.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("unit_price_check");
    }
}
