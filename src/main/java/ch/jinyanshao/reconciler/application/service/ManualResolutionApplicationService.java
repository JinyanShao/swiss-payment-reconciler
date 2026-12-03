package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.in.ManualReviewItem;
import ch.jinyanshao.reconciler.application.port.out.BankTransactionRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.InvoiceRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.LedgerRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.ReconciliationRepositoryPort;
import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.exception.DuplicateResourceException;
import ch.jinyanshao.reconciler.domain.exception.ResourceNotFoundException;
import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import ch.jinyanshao.reconciler.domain.service.LedgerPostingFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ManualResolutionApplicationService {

    private final ReconciliationRepositoryPort reconciliationRepository;
    private final BankTransactionRepositoryPort bankTransactionRepository;
    private final InvoiceRepositoryPort invoiceRepository;
    private final LedgerRepositoryPort ledgerRepository;
    private final Clock clock;

    public ManualResolutionApplicationService(
            ReconciliationRepositoryPort reconciliationRepository,
            BankTransactionRepositoryPort bankTransactionRepository,
            InvoiceRepositoryPort invoiceRepository,
            LedgerRepositoryPort ledgerRepository,
            Clock clock
    ) {
        this.reconciliationRepository = reconciliationRepository;
        this.bankTransactionRepository = bankTransactionRepository;
        this.invoiceRepository = invoiceRepository;
        this.ledgerRepository = ledgerRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ManualReviewItem> listPendingManualReviews() {
        return reconciliationRepository.findUnresolvedManualReviewQueue().stream()
                .map(record -> {
                    BankTransaction tx = bankTransactionRepository.findById(record.bankTransactionId())
                            .orElseThrow(() -> new IllegalStateException(
                                    "Orphan reconciliation record missing bank transaction " + record.bankTransactionId()));
                    return new ManualReviewItem(record, tx);
                })
                .toList();
    }

    @Transactional
    public ReconciliationRecord allocateSuspenseToInvoice(
            UUID reconciliationRecordId,
            UUID targetInvoiceId,
            String resolutionNote
    ) {
        ReconciliationRecord record = reconciliationRepository.findById(reconciliationRecordId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Reconciliation record not found: " + reconciliationRecordId));
        if (record.resolved() || !record.requiresManualReview()) {
            throw new DomainValidationException(
                    "Reconciliation record %s is already resolved or does not require manual review"
                            .formatted(reconciliationRecordId));
        }
        if (!record.suspenseAmount().isPositive()) {
            throw new DomainValidationException(
                    "Reconciliation record %s has no suspense balance eligible for invoice allocation; "
                            + "use acknowledge endpoint for non-suspense review items"
                            .formatted(reconciliationRecordId));
        }

        BankTransaction tx = bankTransactionRepository.findById(record.bankTransactionId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Bank transaction not found: " + record.bankTransactionId()));
        Invoice invoice = invoiceRepository.findById(targetInvoiceId)
                .orElseThrow(() -> new ResourceNotFoundException("Invoice not found: " + targetInvoiceId));

        Instant now = clock.instant();
        Invoice.PaymentApplication application = invoice.applyPayment(record.suspenseAmount(), now);
        Invoice savedInvoice = invoiceRepository.save(application.updatedInvoice());

        JournalEntry allocationEntry = LedgerPostingFactory.forManualAllocation(
                tx,
                savedInvoice,
                application.appliedToReceivable(),
                application.overpaymentPortion(),
                LocalDate.now(clock),
                now
        );
        JournalEntry savedEntry = ledgerRepository.save(allocationEntry);

        String note = (resolutionNote == null || resolutionNote.isBlank())
                ? "Manually allocated to invoice " + savedInvoice.invoiceNumber()
                : resolutionNote.trim();
        ReconciliationRecord resolvedRecord = record.markManuallyResolved(
                savedInvoice.id(),
                savedEntry.id(),
                application.appliedToReceivable(),
                application.overpaymentPortion(),
                note,
                now
        );
        // Optimistic lock (@Version) on reconciliation_records prevents concurrent double-allocation
        return reconciliationRepository.save(resolvedRecord);
    }

    @Transactional
    public ReconciliationRecord acknowledgeReviewItem(UUID reconciliationRecordId, String resolutionNote) {
        ReconciliationRecord record = reconciliationRepository.findById(reconciliationRecordId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Reconciliation record not found: " + reconciliationRecordId));
        if (record.resolved() || !record.requiresManualReview()) {
            throw new DomainValidationException(
                    "Reconciliation record %s is already resolved or does not require manual review"
                            .formatted(reconciliationRecordId));
        }
        if (record.suspenseAmount().isPositive()) {
            throw new DomainValidationException(
                    "Reconciliation record %s holds a positive suspense balance (%s) and must be allocated or reversed"
                            .formatted(reconciliationRecordId, record.suspenseAmount()));
        }
        String note = (resolutionNote == null || resolutionNote.isBlank())
                ? "Reviewed and acknowledged by finance operator"
                : resolutionNote.trim();
        return reconciliationRepository.save(record.markAcknowledged(note, clock.instant()));
    }

    @Transactional
    public JournalEntry reverseJournalEntry(UUID journalEntryId, String reason) {
        JournalEntry original = ledgerRepository.findById(journalEntryId)
                .orElseThrow(() -> new ResourceNotFoundException("Journal entry not found: " + journalEntryId));
        if (original.entryType() == JournalEntryType.REVERSAL) {
            throw new DomainValidationException("Cannot reverse a reversal journal entry: " + journalEntryId);
        }
        if (ledgerRepository.existsByReversalOfEntryId(journalEntryId)) {
            throw new DuplicateResourceException(
                    "Journal entry %s has already been reversed".formatted(journalEntryId));
        }
        Instant now = clock.instant();
        JournalEntry reversal = original.createReversal(LocalDate.now(clock), reason, now);
        return ledgerRepository.save(reversal);
    }
}
