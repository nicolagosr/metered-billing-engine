package dev.meteredbilling.tariffs;

import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tariffs")
class TariffController {

    private final TariffService tariffs;

    TariffController(TariffService tariffs) {
        this.tariffs = tariffs;
    }

    @PostMapping
    ResponseEntity<Tariff> create(@RequestBody NewTariff request) {
        Tariff tariff = tariffs.create(request);
        return ResponseEntity.created(URI.create("/api/v1/tariffs/" + tariff.id())).body(tariff);
    }

    @PostMapping("/{id}/versions")
    Tariff addVersion(@PathVariable UUID id, @RequestBody NewTariffVersion request) {
        return tariffs.addVersion(id, request);
    }

    @GetMapping("/{id}")
    Tariff get(@PathVariable UUID id) {
        return tariffs.get(id);
    }
}
