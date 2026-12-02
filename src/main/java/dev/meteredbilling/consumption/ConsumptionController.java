package dev.meteredbilling.consumption;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ConsumptionController {

    private final ConsumptionService consumption;

    ConsumptionController(ConsumptionService consumption) {
        this.consumption = consumption;
    }

    /** {@code GET /api/v1/meters/{id}/consumption?from=2026-01-01T00:00:00Z&to=2026-02-01T00:00:00Z} */
    @GetMapping("/api/v1/meters/{meterId}/consumption")
    Consumption consumption(@PathVariable UUID meterId, @RequestParam @DateTimeFormat(iso = ISO.DATE_TIME) OffsetDateTime from,
                            @RequestParam @DateTimeFormat(iso = ISO.DATE_TIME) OffsetDateTime to) {
        return consumption.consumption(meterId, from.toInstant(), to.toInstant());
    }
}
