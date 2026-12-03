package ch.jinyanshao.reconciler.domain.model;

import java.time.Instant;
import java.util.UUID;

public record ReconciliationRecord(
        UUID id,
        UUID bankTransactionId,
        UUID invoiceId,
        UUID journalEntryId,
        ReconciliationOutcome outcome,
        Money appliedAmount,
        Money overpaymentAmount,
        Money suspenseAmount,
        boolean requiresManualReview,
        boolean resolved,
        String resolutionNote,
        Instant createdAt,
        Instant resolvedAt,
        long version
) {

    public ReconciliationRecord markManuallyResolved(
            UUID resolvedInvoiceId,
            UUID allocationJournalEntryId,
            Money applied,
            Money overpayment,
            String note,
            Instant now
    ) {
        return new ReconciliationRecord(
                id,
                bankTransactionId,
                resolvedInvoiceId,
                allocationJournalEntryId,
                ReconciliationOutcome.MANUALLY_RESOLVED,
                applied,
                overpayment,
                Money.zero(applied.currency()),
                false,
                true,
                note,
                createdAt,
                now,
                version
        );
    }

    public ReconciliationRecord markAcknowledged(String note, Instant now) {
        return new ReconciliationRecord(
                id,
                bankTransactionId,
                invoiceId,
                journalEntryId,
                outcome,
                appliedAmount,
                overpaymentAmount,
                suspenseAmount,
                false,
                true,
                note,
                createdAt,
                now,
                version
        );
    }
}
