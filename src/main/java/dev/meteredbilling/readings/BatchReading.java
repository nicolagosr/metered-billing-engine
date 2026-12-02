package dev.meteredbilling.readings;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record BatchReading(
        @NotNull UUID meterId,
        @NotBlank @Size(max = 128) String deviceReadingId,
        @NotNull OffsetDateTime readAt,
        @NotNull @DecimalMin("0") @Digits(integer = 15, fraction = 3) BigDecimal value) {

    ReadingSubmission submission() {
        return new ReadingSubmission(deviceReadingId, readAt, value);
    }
}
