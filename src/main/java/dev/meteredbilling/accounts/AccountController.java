package dev.meteredbilling.accounts;

import jakarta.validation.Valid;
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
@RequestMapping("/api/v1/accounts")
class AccountController {

    private final AccountService accounts;

    AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    ResponseEntity<Account> open(@Valid @RequestBody NewAccount request) {
        Account account = accounts.open(request);
        return ResponseEntity.created(URI.create("/api/v1/accounts/" + account.id())).body(account);
    }

    @GetMapping("/{id}")
    Account get(@PathVariable UUID id) {
        return accounts.get(id);
    }

    @PostMapping("/{id}/meters")
    ResponseEntity<Meter> addMeter(@PathVariable UUID id, @Valid @RequestBody NewMeter request) {
        Meter meter = accounts.addMeter(id, request);
        return ResponseEntity.status(201).body(meter);
    }
}
