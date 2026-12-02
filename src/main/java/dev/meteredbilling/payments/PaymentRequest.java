package dev.meteredbilling.payments;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.Currency;

/** The amount must not have more decimals than the currency allows; that is checked when it becomes Money. */
public record PaymentRequest(@NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal amount,
                             @NotNull Currency currency) {
}
