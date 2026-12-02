package dev.meteredbilling.consumption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.IntegrationTest;
import dev.meteredbilling.accounts.Meter;
import dev.meteredbilling.readings.Anomaly;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ConsumptionIT extends IntegrationTest {

    @Autowired
    ConsumptionService consumption;

    private static final Instant JAN_1 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant FEB_1 = Instant.parse("2026-02-01T00:00:00Z");

    @Test
    @DisplayName("pro-rated from the stored valid readings; anomalies are excluded")
    void anomaliesExcluded() {
        Meter meter = aMeter();
        read(meter, "a", "2025-12-31T12:00:00Z", "1000");
        read(meter, "b", "2026-02-01T12:00:00Z", "1320");
        assertThat(read(meter, "reset", "2026-01-20T00:00:00Z", "3").reading().anomaly()).isEqualTo(Anomaly.BELOW_PREVIOUS);
        assertThat(read(meter, "spike", "2026-01-10T00:00:00Z", "9999").reading().anomaly()).isEqualTo(Anomaly.ABOVE_NEXT);

        Consumption january = consumption.consumption(meter.id(), JAN_1, FEB_1);

        // 320 kWh over 32 days is 10 kWh a day; the half day on each side is pro-rated away.
        assertThat(january.registerAtFrom()).isEqualByComparingTo("1005");
        assertThat(january.registerAtTo()).isEqualByComparingTo("1315");
        assertThat(january.quantity()).isEqualByComparingTo("310");
        assertThat(january.startsAtFirstReading()).isFalse();
    }

    @Test
    @DisplayName("a period that ends after the last valid reading is incomplete")
    void incomplete() {
        Meter meter = aMeter();
        read(meter, "a", "2026-01-01T00:00:00Z", "1000");
        read(meter, "b", "2026-01-31T00:00:00Z", "1300");

        assertThatThrownBy(() -> consumption.consumption(meter.id(), JAN_1, FEB_1))
                .isInstanceOf(ReadingsIncompleteException.class)
                .satisfies(e -> assertThat(((ReadingsIncompleteException) e).properties())
                        .containsEntry("coveredUntil", "2026-01-31T00:00:00Z"));
    }

    @Test
    @DisplayName("a meter first read inside the period is billed from that reading")
    void commissionedMidPeriod() {
        Meter meter = aMeter();
        read(meter, "first", "2026-01-15T00:00:00Z", "0");
        read(meter, "end", "2026-02-01T00:00:00Z", "170");

        Consumption january = consumption.consumption(meter.id(), JAN_1, FEB_1);

        assertThat(january.quantity()).isEqualByComparingTo("170");
        assertThat(january.startsAtFirstReading()).isTrue();
    }
}
