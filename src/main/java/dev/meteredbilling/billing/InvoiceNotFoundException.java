package dev.meteredbilling.billing;

import dev.meteredbilling.shared.NotFoundException;
import java.util.UUID;

public class InvoiceNotFoundException extends NotFoundException {

    public InvoiceNotFoundException(UUID id) {
        super("invoice", id);
    }
}
