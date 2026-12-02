package dev.meteredbilling.shared;

/**
 * An idempotency key (a device reading id, a payment's {@code Idempotency-Key}) was replayed
 * with a payload that differs from the one first stored under it.
 */
public class IdempotencyConflictException extends ConflictException {

    public IdempotencyConflictException(String what, String key) {
        super("IDEMPOTENCY_CONFLICT",
                what + " '" + key + "' was already used with a different payload");
    }
}
