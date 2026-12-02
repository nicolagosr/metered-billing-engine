package dev.meteredbilling.accounts;

import java.util.UUID;

public interface AccountService {

    Account open(NewAccount account);

    Meter addMeter(UUID accountId, NewMeter meter);

    Account get(UUID id);

    /**
     * Reads the account under {@code SELECT … FOR NO KEY UPDATE}. Billing runs for one account
     * serialise on this lock, so a second run for the same period sees the first one's invoice
     * instead of computing another.
     */
    Account lockForBilling(UUID id);
}
