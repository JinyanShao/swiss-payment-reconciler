package ch.jinyanshao.reconciler.application.port.in;

import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import java.math.BigDecimal;
import java.time.LocalDate;

public record IssueInvoiceCommand(
        String invoiceNumber,
        String creditorIban,
        StructuredAddress creditorAddress,
        StructuredAddress debtorAddress,
        ReferenceType referenceType,
        String paymentReference,
        Currency currency,
        BigDecimal totalAmount,
        LocalDate issueDate,
        LocalDate dueDate,
        String additionalInfo
) {
}
