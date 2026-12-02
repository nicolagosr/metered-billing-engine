package dev.meteredbilling.tariffs;

import java.util.UUID;

public interface TariffService {

    Tariff create(NewTariff tariff);

    /**
     * Appends a version. Versions are append-only and immutable: the new one must start after
     * the latest, and (enforced in the database once invoices exist) after every invoiced period
     * of every account on the tariff, so an issued invoice can always be explained by the
     * versions that were in force.
     */
    Tariff addVersion(UUID tariffId, NewTariffVersion version);

    Tariff get(UUID id);

    /**
     * Reads the tariff under a {@code FOR SHARE} lock, so no version can be added until the
     * caller's transaction ends. Billing calls this before pricing a period.
     */
    Tariff getForBilling(UUID id);
}
