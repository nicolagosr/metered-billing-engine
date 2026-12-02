package dev.meteredbilling.payments;

import dev.meteredbilling.shared.money.Money;
import java.time.Instant;
import java.util.UUID;

public record Payment(UUID id, UUID invoiceId, String idempotencyKey, Money amount, Instant receivedAt) {
}
