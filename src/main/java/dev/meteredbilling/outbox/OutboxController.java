package dev.meteredbilling.outbox;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only view of the outbox, for operators and for the README walkthrough. */
@RestController
class OutboxController {

    private final Outbox outbox;

    OutboxController(Outbox outbox) {
        this.outbox = outbox;
    }

    @GetMapping("/api/v1/outbox/events")
    List<OutboxEvent> recent(@RequestParam(defaultValue = "20") @Min(1) @Max(500) int limit) {
        return outbox.recent(limit);
    }
}
