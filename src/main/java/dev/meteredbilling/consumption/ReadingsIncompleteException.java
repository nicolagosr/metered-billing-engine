package dev.meteredbilling.consumption;

import dev.meteredbilling.shared.ConflictException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Consumption was asked for beyond the last valid reading of a meter. Billing refuses the
 * period until a reading at or after its end arrives; it never extrapolates.
 */
public class ReadingsIncompleteException extends ConflictException {

    public ReadingsIncompleteException(UUID meterId, Instant needed, Instant coveredUntil) {
        super("READINGS_INCOMPLETE",
                "meter " + meterId + " has no valid reading at or after " + needed
                        + (coveredUntil == null ? " (no valid readings at all)" : " (last valid reading at " + coveredUntil + ")"),
                properties(meterId, coveredUntil));
    }

    private static Map<String, Object> properties(UUID meterId, Instant coveredUntil) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("meterId", meterId.toString());
        if (coveredUntil != null) {
            properties.put("coveredUntil", coveredUntil.toString());
        }
        return properties;
    }
}
