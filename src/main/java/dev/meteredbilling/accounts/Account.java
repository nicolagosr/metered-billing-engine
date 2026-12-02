package dev.meteredbilling.accounts;

import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

public record Account(UUID id, String name, UUID tariffId, Currency currency, List<Meter> meters, Instant createdAt) {
}
