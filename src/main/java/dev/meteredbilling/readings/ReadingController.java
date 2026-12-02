package dev.meteredbilling.readings;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class ReadingController {

    /**
     * A malformed batch (a missing field, a negative value) is rejected whole with 400: that is
     * a client bug. A well-formed batch is applied item by item.
     */
    record BatchRequest(@NotEmpty @Size(max = 1000) List<@Valid BatchReading> readings) {
    }

    private final ReadingIngestion ingestion;

    ReadingController(ReadingIngestion ingestion) {
        this.ingestion = ingestion;
    }

    /** 201 for a new reading, 200 with the stored reading for an exact replay, 409 otherwise. */
    @PostMapping("/meters/{meterId}/readings")
    ResponseEntity<MeterReading> ingest(@PathVariable UUID meterId, @Valid @RequestBody ReadingSubmission request) {
        IngestionResult result = ingestion.ingest(meterId, request);
        if (result.replayed()) {
            return ResponseEntity.ok(result.reading());
        }
        return ResponseEntity
                .created(URI.create("/api/v1/meters/" + meterId + "/readings/" + result.reading().id()))
                .body(result.reading());
    }

    @PostMapping("/readings/batch")
    BatchResult ingestBatch(@Valid @RequestBody BatchRequest request) {
        return ingestion.ingestBatch(request.readings());
    }

    @GetMapping("/meters/{meterId}/readings")
    List<MeterReading> readings(@PathVariable UUID meterId, @RequestParam(required = false) ReadingStatus status) {
        return ingestion.readings(meterId, status);
    }
}
