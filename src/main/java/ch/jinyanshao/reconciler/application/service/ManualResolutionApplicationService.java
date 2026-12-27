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
import ch.jinyanshao.reconciler.domain.model.InvoiceStatus;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.MatchingCandidate;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import ch.jinyanshao.reconciler.domain.service.InvoiceMatchingAdvisor;
import ch.jinyanshao.reconciler.domain.service.LedgerPostingFactory;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ManualResolutionApplicationService {

    private static final int MAX_MATCH_SUGGESTIONS = 3;

    private final ReconciliationRepositoryPort reconciliationRepository;
    private final BankTransactionRepositoryPort bankTransactionRepository;
    private final InvoiceRepositoryPort invoiceRepository;
    private final LedgerRepositoryPort ledgerRepository;
    private final InvoiceMatchingAdvisor matchingAdvisor;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    public ManualResolutionApplicationService(
            ReconciliationRepositoryPort reconciliationRepository,
            BankTransactionRepositoryPort bankTransactionRepository,
            InvoiceRepositoryPort invoiceRepository,
            LedgerRepositoryPort ledgerRepository,
            InvoiceMatchingAdvisor matchingAdvisor,
            MeterRegistry meterRegistry,
            Clock clock
    ) {
        this.reconciliationRepository = reconciliationRepository;
        this.bankTransactionRepository = bankTransactionRepository;
        this.invoiceRepository = invoiceRepository;
        this.ledgerRepository = ledgerRepository;
        this.matchingAdvisor = matchingAdvisor;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        Gauge.builder(
                        "reconciler.manual_review.pending",
                        reconciliationRepository,
                        ReconciliationRepositoryPort::countUnresolvedManualReviewQueue
                )
                .description("Current number of unresolved reconciliation items awaiting manual review")
                .register(meterRegistry);
    }

    @Transactional(readOnly = true)
    public List<ManualReviewItem> listPendingManualReviews() {
        List<ReconciliationRecord> queue = reconciliationRepository.findUnresolvedManualReviewQueue();
        if (queue.isEmpty()) {
            return List.of();
        }
        List<Invoice> payableInvoices = new ArrayList<>();
        payableInvoices.addAll(invoiceRepository.findAll(InvoiceStatus.OPEN));
        payableInvoices.addAll(invoiceRepository.findAll(InvoiceStatus.PARTIALLY_PAID));

        return queue.stream()
                .map(record -> {
                    BankTransaction tx = bankTransactionRepository.findById(record.bankTransactionId())
                            .orElseThrow(() -> new IllegalStateException(
                                    "Orphan reconciliation record missing bank transaction " + record.bankTransactionId()));
                    List<MatchingCandidate> suggestions = matchingAdvisor.suggestMatches(
                            record, tx, payableInvoices, MAX_MATCH_SUGGESTIONS);
                    return new ManualReviewItem(record, tx, suggestions);
                })
                .toList();
    }

    @Transactional
    public ReconciliationRecord allocateSuspenseToInvoice(
            UUID reconciliationRecordId,
            UUID targetInvoiceId,
            String resolutionNote
    ) {
        return allocateSuspenseToInvoice(reconciliationRecordId, targetInvoiceId, resolutionNote, null);
    }

    @Transactional
    public ReconciliationRecord allocateSuspenseToInvoice(
            UUID reconciliationRecordId,
            UUID targetInvoiceId,
            String resolutionNote,
            String actor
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
                now,
                actor
        );
        // Deliberately fail-fast (HTTP 409) without blind auto-retry:
        // a conflict on reconciliation_records means another operator already allocated this suspense item,
        // and a conflict on invoices requires the operator to re-confirm against the latest balance/status.
        ReconciliationRecord saved = reconciliationRepository.save(resolvedRecord);
        meterRegistry.counter("reconciler.manual_review.resolved", "action", "allocate").increment();
        return saved;
    }

    @Transactional
    public ReconciliationRecord acknowledgeReviewItem(UUID reconciliationRecordId, String resolutionNote) {
        return acknowledgeReviewItem(reconciliationRecordId, resolutionNote, null);
    }

    @Transactional
    public ReconciliationRecord acknowledgeReviewItem(
            UUID reconciliationRecordId,
            String resolutionNote,
            String actor
    ) {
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
        ReconciliationRecord saved = reconciliationRepository.save(record.markAcknowledged(note, clock.instant(), actor));
        meterRegistry.counter("reconciler.manual_review.resolved", "action", "acknowledge").increment();
        return saved;
    }

    @Transactional
    public JournalEntry reverseJournalEntry(UUID journalEntryId, String reason) {
        return reverseJournalEntry(journalEntryId, reason, null);
    }

    @Transactional
    public JournalEntry reverseJournalEntry(UUID journalEntryId, String reason, String actor) {
        JournalEntry original = ledgerRepository.findById(journalEntryId)
                .orElseThrow(() -> new ResourceNotFoundException("Journal entry not found: " + journalEntryId));
        if (original.entryType() == JournalEntryType.REVERSAL) {
            throw new DomainValidationException("Cannot reverse a reversal journal entry: " + journalEntryId);
        }
        if (original.entryType() == JournalEntryType.INVOICE_ISSUED) {
            throw new DomainValidationException(
                    ("Journal entry %s (INVOICE_ISSUED) is owned by the invoice sub-ledger; "
                            + "use POST /api/v1/invoices/{id}/cancel to cancel an OPEN invoice and reverse its ledger entry atomically")
                            .formatted(journalEntryId));
        }
        if (!original.entryType().supportsDirectGlReversal()) {
            throw new DomainValidationException(
                    ("Direct GL reversal of %s journal entry %s is not permitted because it is linked to "
                            + "invoice/reconciliation sub-ledger state and would desynchronize balances")
                            .formatted(original.entryType(), journalEntryId));
        }
        if (ledgerRepository.existsByReversalOfEntryId(journalEntryId)) {
            throw new DuplicateResourceException(
                    "Journal entry %s has already been reversed".formatted(journalEntryId));
        }
        Instant now = clock.instant();
        JournalEntry reversal = original.createReversal(LocalDate.now(clock), reason, now, actor);
        JournalEntry saved = ledgerRepository.save(reversal);
        meterRegistry.counter("reconciler.ledger.reversals").increment();
        return saved;
    }
}
