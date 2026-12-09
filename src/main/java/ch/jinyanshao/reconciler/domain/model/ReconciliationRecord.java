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
        String resolvedBy,
        long version
) {

    public ReconciliationRecord(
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
        this(id, bankTransactionId, invoiceId, journalEntryId, outcome, appliedAmount,
                overpaymentAmount, suspenseAmount, requiresManualReview, resolved,
                resolutionNote, createdAt, resolvedAt, null, version);
    }

    public ReconciliationRecord markManuallyResolved(
            UUID resolvedInvoiceId,
            UUID allocationJournalEntryId,
            Money applied,
            Money overpayment,
            String note,
            Instant now
    ) {
        return markManuallyResolved(resolvedInvoiceId, allocationJournalEntryId, applied, overpayment, note, now, "api-operator");
    }

    public ReconciliationRecord markManuallyResolved(
            UUID resolvedInvoiceId,
            UUID allocationJournalEntryId,
            Money applied,
            Money overpayment,
            String note,
            Instant now,
            String actor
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
                normalizeActor(actor),
                version
        );
    }

    public ReconciliationRecord markAcknowledged(String note, Instant now) {
        return markAcknowledged(note, now, "api-operator");
    }

    public ReconciliationRecord markAcknowledged(String note, Instant now, String actor) {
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
                normalizeActor(actor),
                version
        );
    }

    private static String normalizeActor(String actor) {
        if (actor == null || actor.isBlank()) {
            return "api-operator";
        }
        String trimmed = actor.trim();
        return trimmed.length() <= 120 ? trimmed : trimmed.substring(0, 120);
    }
}
