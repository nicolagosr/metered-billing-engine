package dev.meteredbilling.readings;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * What a device sends: the register value at an instant, under an id unique per meter. The
 * value is validated to the precision the database stores (three decimals, kWh to the Wh),
 * so a replay can be compared exactly with what was stored.
 */
public record ReadingSubmission(
        @NotBlank @Size(max = 128) String deviceReadingId,
        @NotNull OffsetDateTime readAt,
        @NotNull @DecimalMin("0") @Digits(integer = 15, fraction = 3) BigDecimal value) {
}
