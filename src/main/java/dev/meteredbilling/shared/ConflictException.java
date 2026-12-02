package dev.meteredbilling.shared;

import java.util.Map;

/**
 * A request that is well formed but conflicts with the current state. Maps to 409 with a
 * stable machine-readable {@code code}, plus optional extra properties for the problem detail.
 */
public class ConflictException extends RuntimeException {

    private final String code;
    private final Map<String, Object> properties;

    public ConflictException(String code, String message) {
        this(code, message, Map.of());
    }

    public ConflictException(String code, String message, Map<String, Object> properties) {
        super(message);
        this.code = code;
        this.properties = Map.copyOf(properties);
    }

    public String code() {
        return code;
    }

    public Map<String, Object> properties() {
        return properties;
    }
}
