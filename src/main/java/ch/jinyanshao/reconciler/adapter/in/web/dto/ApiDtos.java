package ch.jinyanshao.reconciler.adapter.in.web.dto;

import ch.jinyanshao.reconciler.application.port.in.ManualReviewItem;
import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.ImportBatch;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalLine;
import ch.jinyanshao.reconciler.domain.model.MatchingCandidate;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.model.TrialBalance;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class ApiDtos {

    private ApiDtos() {
    }

    public record AddressDto(
            @NotBlank @Size(max = 70) String name,
            @NotBlank @Size(max = 70) String street,
            @NotBlank @Size(max = 16) String houseNumber,
            @NotBlank @Size(max = 16) String postalCode,
            @NotBlank @Size(max = 35) String town,
            @NotBlank @Size(min = 2, max = 2) String countryCode
    ) {
        public StructuredAddress toDomain() {
            return new StructuredAddress(name, street, houseNumber, postalCode, town, countryCode);
        }

        public static AddressDto fromDomain(StructuredAddress addr) {
            return new AddressDto(
                    addr.name(), addr.street(), addr.houseNumber(),
                    addr.postalCode(), addr.town(), addr.countryCode());
        }
    }

    public record IssueInvoiceRequest(
            @NotBlank @Size(max = 64) String invoiceNumber,
            @NotBlank String creditorIban,
            @NotNull @Valid AddressDto creditorAddress,
            @NotNull @Valid AddressDto debtorAddress,
            @NotNull ReferenceType referenceType,
            @NotBlank String paymentReference,
            @NotNull Currency currency,
            @NotNull @DecimalMin(value = "0.01") @DecimalMax(value = "999999999.95") @Digits(integer = 9, fraction = 2) BigDecimal totalAmount,
            @NotNull LocalDate issueDate,
            @NotNull LocalDate dueDate,
            @Size(max = 140) String additionalInfo
    ) {
    }

    public record CancelInvoiceRequest(@Size(max = 200) String reason) {
    }

    public record ManualAllocationRequest(
            @NotNull UUID invoiceId,
            @Size(max = 280) String resolutionNote
    ) {
    }

    public record AcknowledgeReviewRequest(
            @Size(max = 280) String resolutionNote
    ) {
    }

    public record ReverseEntryRequest(
            @NotBlank @Size(max = 220) String reason
    ) {
    }

    public record InvoiceResponse(
            UUID id,
            String invoiceNumber,
            String creditorIban,
            boolean qrIban,
            AddressDto creditorAddress,
            AddressDto debtorAddress,
            ReferenceType referenceType,
            String normalizedReference,
            Currency currency,
            BigDecimal totalAmount,
            BigDecimal paidAmount,
            BigDecimal remainingAmount,
            BigDecimal overpaidAmount,
            String status,
            LocalDate issueDate,
            LocalDate dueDate,
            String additionalInfo,
            long version,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static InvoiceResponse fromDomain(Invoice inv) {
            return new InvoiceResponse(
                    inv.id(),
                    inv.invoiceNumber(),
                    inv.creditorIban().value(),
                    inv.creditorIban().isQrIban(),
                    AddressDto.fromDomain(inv.creditorAddress()),
                    AddressDto.fromDomain(inv.debtorAddress()),
                    inv.paymentReference().type(),
                    inv.paymentReference().normalizedValue(),
                    inv.totalAmount().currency(),
                    inv.totalAmount().amount(),
                    inv.paidAmount().amount(),
                    inv.remainingAmount().amount(),
                    inv.overpaidAmount().amount(),
                    inv.status().name(),
                    inv.issueDate(),
                    inv.dueDate(),
                    inv.additionalInfo(),
                    inv.version(),
                    inv.createdAt(),
                    inv.updatedAt()
            );
        }
    }

    public record ReconciliationRecordResponse(
            UUID id,
            UUID bankTransactionId,
            UUID invoiceId,
            UUID journalEntryId,
            String outcome,
            Currency currency,
            BigDecimal appliedAmount,
            BigDecimal overpaymentAmount,
            BigDecimal suspenseAmount,
            boolean requiresManualReview,
            boolean resolved,
            String resolutionNote,
            Instant createdAt,
            Instant resolvedAt,
            String resolvedBy
    ) {
        public static ReconciliationRecordResponse fromDomain(ReconciliationRecord r) {
            return new ReconciliationRecordResponse(
                    r.id(),
                    r.bankTransactionId(),
                    r.invoiceId(),
                    r.journalEntryId(),
                    r.outcome().name(),
                    r.appliedAmount().currency(),
                    r.appliedAmount().amount(),
                    r.overpaymentAmount().amount(),
                    r.suspenseAmount().amount(),
                    r.requiresManualReview(),
                    r.resolved(),
                    r.resolutionNote(),
                    r.createdAt(),
                    r.resolvedAt(),
                    r.resolvedBy()
            );
        }
    }

    public record ImportBatchResponse(
            UUID id,
            String fileName,
            String fileSha256,
            String status,
            String messageType,
            String messageId,
            String accountIban,
            Instant creationTimestamp,
            int totalEntries,
            int processedEntries,
            int duplicateEntries,
            Instant importedAt
    ) {
        public static ImportBatchResponse fromDomain(ImportBatch b) {
            return new ImportBatchResponse(
                    b.id(),
                    b.fileName(),
                    b.fileSha256(),
                    b.status().name(),
                    b.messageType().name(),
                    b.messageId(),
                    b.accountIban().value(),
                    b.creationTimestamp(),
                    b.totalEntries(),
                    b.processedEntries(),
                    b.duplicateEntries(),
                    b.importedAt()
            );
        }
    }

    public record ImportReconciliationResponse(
            ImportBatchResponse batch,
            boolean idempotentReplay,
            List<ReconciliationRecordResponse> records
    ) {
    }

    public record MatchingCandidateResponse(
            UUID invoiceId,
            String invoiceNumber,
            String debtorName,
            Currency currency,
            BigDecimal remainingAmount,
            LocalDate dueDate,
            int confidenceScore,
            List<String> matchReasons
    ) {
        public static MatchingCandidateResponse fromDomain(MatchingCandidate candidate) {
            return new MatchingCandidateResponse(
                    candidate.invoiceId(),
                    candidate.invoiceNumber(),
                    candidate.debtorName(),
                    candidate.currency(),
                    candidate.remainingAmount(),
                    candidate.dueDate(),
                    candidate.confidenceScore(),
                    candidate.matchReasons()
            );
        }
    }

    public record ManualReviewItemResponse(
            ReconciliationRecordResponse record,
            UUID bankTransactionId,
            String bankTxReference,
            LocalDate bookingDate,
            Currency currency,
            BigDecimal amount,
            String rawReference,
            String debtorName,
            String remittanceUnstructured,
            List<MatchingCandidateResponse> suggestions
    ) {
        public static ManualReviewItemResponse fromDomain(ReconciliationRecord rec, BankTransaction tx) {
            return fromDomain(new ManualReviewItem(rec, tx, List.of()));
        }

        public static ManualReviewItemResponse fromDomain(ManualReviewItem item) {
            ReconciliationRecord rec = item.record();
            BankTransaction tx = item.transaction();
            return new ManualReviewItemResponse(
                    ReconciliationRecordResponse.fromDomain(rec),
                    tx.id(),
                    tx.bankTxReference(),
                    tx.bookingDate(),
                    tx.amount().currency(),
                    tx.amount().amount(),
                    tx.rawReference(),
                    tx.debtorName(),
                    tx.remittanceUnstructured(),
                    item.suggestions().stream().map(MatchingCandidateResponse::fromDomain).toList()
            );
        }
    }

    public record JournalLineResponse(
            UUID id,
            String accountCode,
            String accountName,
            String side,
            Currency currency,
            BigDecimal amount,
            String memo
    ) {
        public static JournalLineResponse fromDomain(JournalLine line) {
            return new JournalLineResponse(
                    line.id(),
                    line.accountCode().code(),
                    line.accountCode().displayName(),
                    line.side().name(),
                    line.amount().currency(),
                    line.amount().amount(),
                    line.memo()
            );
        }
    }

    public record JournalEntryResponse(
            UUID id,
            Long entryNumber,
            String entryType,
            String referenceId,
            String description,
            LocalDate postingDate,
            Currency currency,
            UUID reversalOfEntryId,
            Instant createdAt,
            String createdBy,
            List<JournalLineResponse> lines
    ) {
        public static JournalEntryResponse fromDomain(JournalEntry entry) {
            return new JournalEntryResponse(
                    entry.id(),
                    entry.entryNumber(),
                    entry.entryType().name(),
                    entry.referenceId(),
                    entry.description(),
                    entry.postingDate(),
                    entry.currency(),
                    entry.reversalOfEntryId(),
                    entry.createdAt(),
                    entry.createdBy(),
                    entry.lines().stream().map(JournalLineResponse::fromDomain).toList()
            );
        }
    }

    public record TrialBalanceResponse(
            Currency currency,
            List<AccountBalanceDto> accounts,
            BigDecimal totalDebit,
            BigDecimal totalCredit,
            boolean balanced
    ) {
        public record AccountBalanceDto(
                String accountCode,
                String accountName,
                String normalSide,
                BigDecimal totalDebit,
                BigDecimal totalCredit,
                BigDecimal netBalance
        ) {
        }

        public static TrialBalanceResponse fromDomain(TrialBalance tb) {
            List<AccountBalanceDto> rows = tb.accounts().stream()
                    .map(a -> new AccountBalanceDto(
                            a.accountCode().code(),
                            a.accountName(),
                            a.normalSide().name(),
                            a.totalDebit(),
                            a.totalCredit(),
                            a.netBalance()))
                    .toList();
            return new TrialBalanceResponse(
                    tb.currency(), rows, tb.totalDebit(), tb.totalCredit(), tb.balanced());
        }
    }
}
