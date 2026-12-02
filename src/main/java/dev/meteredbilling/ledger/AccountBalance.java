package dev.meteredbilling.ledger;

import dev.meteredbilling.shared.money.Money;
import java.util.UUID;

/**
 * A customer's position, derived from the ledger alone. {@code receivable} is what they owe
 * (debit-normal), {@code revenue} what has been billed net of voids (credit-normal), and
 * {@code cash} what they paid. With the posting rules in force, {@code receivable = revenue - cash}.
 */
public record AccountBalance(UUID accountId, Money receivable, Money revenue, Money cash) {
}
