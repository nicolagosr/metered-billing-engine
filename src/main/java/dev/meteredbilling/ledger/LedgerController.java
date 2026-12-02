package dev.meteredbilling.ledger;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class LedgerController {

    private final Ledger ledger;

    LedgerController(Ledger ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/accounts/{accountId}/balance")
    AccountBalance balance(@PathVariable UUID accountId) {
        return ledger.balance(accountId);
    }

    @GetMapping("/accounts/{accountId}/journal")
    List<JournalEntry> journal(@PathVariable UUID accountId) {
        return ledger.entries(accountId);
    }

    @GetMapping("/ledger/trial-balance")
    TrialBalance trialBalance() {
        return ledger.trialBalance();
    }
}
