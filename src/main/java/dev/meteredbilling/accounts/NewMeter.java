package dev.meteredbilling.accounts;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record NewMeter(@NotBlank @Size(max = 64) String serialNumber) {
}
