package ch.jinyanshao.reconciler.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record ParsedBankMessage(
        Iso20022MessageType messageType,
        String messageId,
        SwissIban primaryAccountIban,
        Instant creationTimestamp,
        List<ParsedTransaction> transactions
) {

    public ParsedBankMessage {
        transactions = List.copyOf(transactions);
    }

    public record ParsedTransaction(
            SwissIban accountIban,
            String idempotencyKey,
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
            String remittanceUnstructured
    ) {
    }
}
