package ch.jinyanshao.reconciler.adapter.in.web;

import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.JournalEntryResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.ReverseEntryRequest;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.TrialBalanceResponse;
import ch.jinyanshao.reconciler.application.service.LedgerQueryApplicationService;
import ch.jinyanshao.reconciler.application.service.ManualResolutionApplicationService;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
@Tag(name = "Double-Entry Ledger", description = "Append-only Swiss KMU general ledger and trial balance")
public class LedgerController {

    private final LedgerQueryApplicationService ledgerQueryService;
    private final ManualResolutionApplicationService manualResolutionService;

    public LedgerController(
            LedgerQueryApplicationService ledgerQueryService,
            ManualResolutionApplicationService manualResolutionService
    ) {
        this.ledgerQueryService = ledgerQueryService;
        this.manualResolutionService = manualResolutionService;
    }

    @GetMapping("/entries")
    @Operation(summary = "List immutable journal entries in posting order")
    public List<JournalEntryResponse> listJournalEntries() {
        return ledgerQueryService.listJournalEntries().stream()
                .map(JournalEntryResponse::fromDomain)
                .toList();
    }

    @PostMapping("/entries/{entryId}/reverse")
    @Operation(summary = "Post an immutable opposite-side reversal for a standalone GL entry (BANK_CHARGE); sub-ledger entries require their lifecycle workflow")
    public JournalEntryResponse reverseEntry(
            @PathVariable UUID entryId,
            @RequestHeader(value = "X-Actor", required = false) String actor,
            @Valid @RequestBody ReverseEntryRequest request
    ) {
        JournalEntry reversal = manualResolutionService.reverseJournalEntry(entryId, request.reason(), actor);
        return JournalEntryResponse.fromDomain(reversal);
    }

    @GetMapping("/trial-balance")
    @Operation(summary = "Compute real-time Swiss KMU trial balance and verify total DEBIT == total CREDIT")
    public TrialBalanceResponse getTrialBalance(@RequestParam(defaultValue = "CHF") Currency currency) {
        return TrialBalanceResponse.fromDomain(ledgerQueryService.getTrialBalance(currency));
    }
}
