package dev.meteredbilling.consumption;

import dev.meteredbilling.consumption.CumulativeRegister.Point;
import dev.meteredbilling.readings.ReadingIngestion;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConsumptionService {

    private final ReadingIngestion readings;

    ConsumptionService(ReadingIngestion readings) {
        this.readings = readings;
    }

    /** The register of {@code meterId} with just the valid readings needed to cover {@code [from, to]}. */
    @Transactional(readOnly = true)
    public CumulativeRegister register(UUID meterId, Instant from, Instant to) {
        return new CumulativeRegister(meterId, readings.validReadingsCovering(meterId, from, to).stream()
                .map(r -> new Point(r.readAt(), r.value()))
                .toList());
    }

    @Transactional(readOnly = true)
    public Consumption consumption(UUID meterId, Instant from, Instant to) {
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("from must be before to");
        }
        CumulativeRegister register = register(meterId, from, to);
        BigDecimal atFrom = register.valueAt(from);
        BigDecimal atTo = register.valueAt(to);
        boolean startsAtFirstReading = register.points().getFirst().at().isAfter(from);
        return new Consumption(meterId, from, to, atFrom, atTo, atTo.subtract(atFrom), "kWh", startsAtFirstReading);
    }
}
