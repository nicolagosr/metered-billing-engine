package dev.meteredbilling.accounts;

import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.shared.Timestamps;
import dev.meteredbilling.tariffs.TariffService;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class JdbcAccountService implements AccountService {

    private static final RowMapper<Meter> METER = (rs, n) -> new Meter(
            rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class),
            rs.getString("serial_number"), rs.getString("unit"), Timestamps.instant(rs, "created_at"));

    private final JdbcTemplate jdbc;
    private final TariffService tariffs;

    JdbcAccountService(JdbcTemplate jdbc, TariffService tariffs) {
        this.jdbc = jdbc;
        this.tariffs = tariffs;
    }

    @Override
    @Transactional
    public Account open(NewAccount account) {
        Currency currency = tariffs.get(account.tariffId()).currency();
        UUID id = jdbc.queryForObject("""
                INSERT INTO accounts (name, tariff_id, currency) VALUES (?, ?, ?) RETURNING id
                """, UUID.class, account.name(), account.tariffId(), currency.getCurrencyCode());
        return get(id);
    }

    @Override
    @Transactional
    public Meter addMeter(UUID accountId, NewMeter meter) {
        get(accountId);
        try {
            return jdbc.queryForObject("""
                    INSERT INTO meters (account_id, serial_number) VALUES (?, ?)
                    RETURNING id, account_id, serial_number, unit, created_at
                    """, METER, accountId, meter.serialNumber());
        } catch (DuplicateKeyException e) {
            throw new ConflictException("METER_SERIAL_TAKEN", "a meter with serial " + meter.serialNumber() + " exists");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Account get(UUID id) {
        return load(id, "");
    }

    @Override
    @Transactional
    public Account lockForBilling(UUID id) {
        return load(id, "FOR NO KEY UPDATE");
    }

    private Account load(UUID id, String lockClause) {
        List<Account> found = jdbc.query(
                "SELECT id, name, tariff_id, currency, created_at FROM accounts WHERE id = ? " + lockClause,
                (rs, n) -> new Account(id, rs.getString("name"), rs.getObject("tariff_id", UUID.class),
                        Currency.getInstance(rs.getString("currency")), List.of(), Timestamps.instant(rs, "created_at")),
                id);
        if (found.isEmpty()) {
            throw new AccountNotFoundException(id);
        }
        Account account = found.getFirst();
        List<Meter> meters = jdbc.query("""
                SELECT id, account_id, serial_number, unit, created_at FROM meters
                 WHERE account_id = ? ORDER BY created_at, id
                """, METER, id);
        return new Account(account.id(), account.name(), account.tariffId(), account.currency(), meters,
                account.createdAt());
    }
}
