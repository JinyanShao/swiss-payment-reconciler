package ch.jinyanshao.reconciler.domain.model;

import java.util.Optional;

public record ReconciliationDecision(
        ReconciliationOutcome outcome,
        Optional<Invoice> updatedInvoice,
        Optional<JournalEntry> journalEntry,
        Money appliedAmount,
        Money overpaymentAmount,
        Money suspenseAmount,
        boolean requiresManualReview,
        String note
) {
}
