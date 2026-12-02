package dev.meteredbilling.tariffs;

import dev.meteredbilling.shared.money.Money;
import java.time.ZoneId;
import java.util.Currency;

public record NewTariff(String code, String name, Currency currency, ZoneId timeZone, NewTariffVersion version) {

    public NewTariff {
        if (code == null || code.isBlank() || name == null || name.isBlank()) {
            throw new IllegalArgumentException("code and name are required");
        }
        if (currency == null || timeZone == null || version == null) {
            throw new IllegalArgumentException("currency, timeZone and version are required");
        }
        Money.minorUnits(currency);
    }
}
