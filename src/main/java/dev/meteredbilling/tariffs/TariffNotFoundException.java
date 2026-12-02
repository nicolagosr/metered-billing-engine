package dev.meteredbilling.tariffs;

import dev.meteredbilling.shared.NotFoundException;
import java.util.UUID;

public class TariffNotFoundException extends NotFoundException {

    public TariffNotFoundException(UUID id) {
        super("tariff", id);
    }
}
