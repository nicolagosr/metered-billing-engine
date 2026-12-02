package dev.meteredbilling.accounts;

import dev.meteredbilling.shared.NotFoundException;
import java.util.UUID;

public class MeterNotFoundException extends NotFoundException {

    public MeterNotFoundException(UUID id) {
        super("meter", id);
    }
}
