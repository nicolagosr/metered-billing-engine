package dev.meteredbilling.tariffs;

import dev.meteredbilling.shared.ConflictException;
import java.time.LocalDate;

public class NoTariffInEffectException extends ConflictException {

    public NoTariffInEffectException(String tariffCode, LocalDate date) {
        super("NO_TARIFF_IN_EFFECT", "tariff " + tariffCode + " has no version in effect on " + date);
    }
}
