package ch.jinyanshao.reconciler.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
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
        Instant importedAt,
        String bankTxCode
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
        bankTxCode = (bankTxCode == null || bankTxCode.isBlank()) ? null : bankTxCode.trim().toUpperCase(Locale.ROOT);
    }

    public BankTransaction(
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
        this(id, batchId, accountIban, idempotencyKey, messageType, bankTxReference, endToEndId,
                creditDebitIndicator, reversal, bookingDate, valueDate, amount, referenceType,
                rawReference, normalizedReference, debtorName, debtorIban, remittanceUnstructured,
                importedAt, null);
    }

    public boolean isIncomingCredit() {
        return creditDebitIndicator == CreditDebitIndicator.CRDT && !reversal;
    }

    /**
     * Returns true only when this transaction is a non-reversal DBIT carrying an explicit
     * ISO 20022 BankTransactionCode (Domain/Family/SubFamily) designating bank charges or fees
     * (Family == CHRG or SubFamily == CHRG/FEES). Free-text remittance strings are never used
     * to classify outgoing debits as bank charges.
     */
    public boolean isExplicitBankCharge() {
        if (creditDebitIndicator != CreditDebitIndicator.DBIT || reversal || bankTxCode == null) {
            return false;
        }
        String[] parts = bankTxCode.split("/");
        if (parts.length < 3) {
            return false;
        }
        String family = parts[1];
        String subFamily = parts[2];
        return "CHRG".equals(family) || "CHRG".equals(subFamily) || "FEES".equals(subFamily);
    }
}
