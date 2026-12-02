package dev.meteredbilling.tariffs;

import dev.meteredbilling.shared.ConflictException;
import dev.meteredbilling.tariffs.TieredPricing.Tier;
import dev.meteredbilling.tariffs.TimeOfUsePricing.TouBand;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class JdbcTariffService implements TariffService {

    private final JdbcTemplate jdbc;

    JdbcTariffService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Tariff create(NewTariff tariff) {
        UUID id;
        try {
            id = jdbc.queryForObject("""
                    INSERT INTO tariffs (code, name, currency, time_zone)
                    VALUES (?, ?, ?, ?)
                    RETURNING id
                    """, UUID.class,
                    tariff.code(), tariff.name(), tariff.currency().getCurrencyCode(), tariff.timeZone().getId());
        } catch (DuplicateKeyException e) {
            throw new ConflictException("TARIFF_CODE_TAKEN", "a tariff with code " + tariff.code() + " already exists");
        }
        insertVersion(id, tariff.version());
        return get(id);
    }

    @Override
    @Transactional
    public Tariff addVersion(UUID tariffId, NewTariffVersion version) {
        // FOR UPDATE conflicts with the FOR SHARE that billing holds while it prices a period,
        // so a version can never appear under a billing run that already read the versions.
        lock(tariffId, "FOR UPDATE");
        LocalDate latest = jdbc.queryForObject(
                "SELECT max(effective_from) FROM tariff_versions WHERE tariff_id = ?", LocalDate.class, tariffId);
        if (latest != null && !version.effectiveFrom().isAfter(latest)) {
            throw new ConflictException("VERSION_NOT_AFTER_LATEST",
                    "versions are append-only: " + version.effectiveFrom() + " is not after the latest version ("
                            + latest + ")");
        }
        insertVersion(tariffId, version);
        return get(tariffId);
    }

    @Override
    @Transactional(readOnly = true)
    public Tariff get(UUID id) {
        return load(id, "");
    }

    @Override
    @Transactional
    public Tariff getForBilling(UUID id) {
        return load(id, "FOR SHARE");
    }

    private void lock(UUID id, String lockClause) {
        List<UUID> found = jdbc.queryForList("SELECT id FROM tariffs WHERE id = ? " + lockClause, UUID.class, id);
        if (found.isEmpty()) {
            throw new TariffNotFoundException(id);
        }
    }

    private void insertVersion(UUID tariffId, NewTariffVersion version) {
        UUID versionId = jdbc.queryForObject("""
                INSERT INTO tariff_versions (tariff_id, effective_from, standing_charge_per_day, pricing_model)
                VALUES (?, ?, ?, ?)
                RETURNING id
                """, UUID.class,
                tariffId, version.effectiveFrom(), version.standingChargePerDay(), version.energy().model());
        switch (version.energy()) {
            case TieredPricing tiered -> {
                for (int i = 0; i < tiered.tiers().size(); i++) {
                    Tier tier = tiered.tiers().get(i);
                    jdbc.update("INSERT INTO tariff_tiers (version_id, position, up_to_kwh, unit_price) VALUES (?, ?, ?, ?)",
                            versionId, i + 1, tier.upToKwh(), tier.unitPrice());
                }
            }
            case TimeOfUsePricing tou -> {
                for (int i = 0; i < tou.bands().size(); i++) {
                    TouBand band = tou.bands().get(i);
                    jdbc.update("INSERT INTO tariff_tou_bands (version_id, band, position, unit_price) VALUES (?, ?, ?, ?)",
                            versionId, band.name(), i + 1, band.unitPrice());
                    for (DailyWindow window : band.windows()) {
                        jdbc.update("""
                                INSERT INTO tariff_tou_windows (version_id, band, starts_at, ends_at)
                                VALUES (?, ?, ?, ?)
                                """, versionId, band.name(), window.from(), window.to());
                    }
                }
            }
        }
    }

    private Tariff load(UUID id, String lockClause) {
        record Header(String code, String name, Currency currency, ZoneId zone, OffsetDateTime createdAt) {
        }
        Header header;
        try {
            header = jdbc.queryForObject(
                    "SELECT code, name, currency, time_zone, created_at FROM tariffs WHERE id = ? " + lockClause,
                    (rs, n) -> new Header(rs.getString("code"), rs.getString("name"),
                            Currency.getInstance(rs.getString("currency")), ZoneId.of(rs.getString("time_zone")),
                            rs.getObject("created_at", OffsetDateTime.class)),
                    id);
        } catch (EmptyResultDataAccessException e) {
            throw new TariffNotFoundException(id);
        }

        Map<UUID, List<Tier>> tiers = new LinkedHashMap<>();
        jdbc.query("""
                SELECT t.version_id, t.up_to_kwh, t.unit_price
                  FROM tariff_tiers t JOIN tariff_versions v ON v.id = t.version_id
                 WHERE v.tariff_id = ?
                 ORDER BY t.version_id, t.position
                """, rs -> {
            tiers.computeIfAbsent(rs.getObject("version_id", UUID.class), k -> new ArrayList<>())
                    .add(new Tier(rs.getBigDecimal("up_to_kwh"), rs.getBigDecimal("unit_price")));
        }, id);

        Map<UUID, Map<String, List<DailyWindow>>> windows = new LinkedHashMap<>();
        jdbc.query("""
                SELECT w.version_id, w.band, w.starts_at, w.ends_at
                  FROM tariff_tou_windows w JOIN tariff_versions v ON v.id = w.version_id
                 WHERE v.tariff_id = ?
                 ORDER BY w.version_id, w.band, w.starts_at
                """, rs -> {
            windows.computeIfAbsent(rs.getObject("version_id", UUID.class), k -> new LinkedHashMap<>())
                    .computeIfAbsent(rs.getString("band"), k -> new ArrayList<>())
                    .add(new DailyWindow(rs.getObject("starts_at", LocalTime.class), rs.getObject("ends_at", LocalTime.class)));
        }, id);

        Map<UUID, List<TouBand>> bands = new LinkedHashMap<>();
        jdbc.query("""
                SELECT b.version_id, b.band, b.unit_price
                  FROM tariff_tou_bands b JOIN tariff_versions v ON v.id = b.version_id
                 WHERE v.tariff_id = ?
                 ORDER BY b.version_id, b.position
                """, rs -> {
            UUID versionId = rs.getObject("version_id", UUID.class);
            String band = rs.getString("band");
            bands.computeIfAbsent(versionId, k -> new ArrayList<>())
                    .add(new TouBand(band, rs.getBigDecimal("unit_price"), windows.get(versionId).get(band)));
        }, id);

        List<TariffVersion> versions = jdbc.query("""
                SELECT id, effective_from, standing_charge_per_day, pricing_model
                  FROM tariff_versions
                 WHERE tariff_id = ?
                 ORDER BY effective_from
                """, (rs, n) -> {
            UUID versionId = rs.getObject("id", UUID.class);
            EnergyPricing energy = switch (rs.getString("pricing_model")) {
                case "TIERED" -> new TieredPricing(tiers.get(versionId));
                case "TIME_OF_USE" -> new TimeOfUsePricing(bands.get(versionId));
                default -> throw new IllegalStateException("unknown pricing model");
            };
            return new TariffVersion(versionId, rs.getObject("effective_from", LocalDate.class),
                    rs.getBigDecimal("standing_charge_per_day"), energy);
        }, id);

        return new Tariff(id, header.code(), header.name(), header.currency(), header.zone(), versions,
                header.createdAt());
    }
}
