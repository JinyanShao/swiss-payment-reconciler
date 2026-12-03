package ch.jinyanshao.reconciler.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

public record BankTransaction(
        UUID id,
        UUID batchId,
        SwissIban accountIban,
        String idempotencyKey,
        Iso20022MessageType messageType,
        String bankTxReference,
        String endToEndId,
        CreditDebitIndicator creditDebitIndicator,
        boolean reversal,
        LocalDate bookingDate,
        LocalDate valueDate,
        Money amount,
        ReferenceType referenceType,
        String rawReference,
        String normalizedReference,
        String debtorName,
        String debtorIban,
        String remittanceUnstructured,
        Instant importedAt
) {

    public BankTransaction {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(batchId, "batchId must not be null");
        Objects.requireNonNull(accountIban, "accountIban must not be null");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
        Objects.requireNonNull(messageType, "messageType must not be null");
        Objects.requireNonNull(creditDebitIndicator, "creditDebitIndicator must not be null");
        Objects.requireNonNull(bookingDate, "bookingDate must not be null");
        Objects.requireNonNull(valueDate, "valueDate must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        Objects.requireNonNull(importedAt, "importedAt must not be null");
    }

    public boolean isIncomingCredit() {
        return creditDebitIndicator == CreditDebitIndicator.CRDT && !reversal;
    }
}
