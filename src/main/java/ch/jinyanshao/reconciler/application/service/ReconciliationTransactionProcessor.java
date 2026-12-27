package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.out.BankTransactionRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.InvoiceRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.LedgerRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.ReconciliationRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage.ParsedTransaction;
import ch.jinyanshao.reconciler.domain.model.ReconciliationDecision;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import ch.jinyanshao.reconciler.domain.service.ReconciliationEngine;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Isolated per-transaction boundary (REQUIRES_NEW) so JPA @Version optimistic lock retries
 * always reload fresh invoice state in a clean persistence context.
 */
@Service
public class ReconciliationTransactionProcessor {

    private final BankTransactionRepositoryPort bankTransactionRepository;
    private final InvoiceRepositoryPort invoiceRepository;
    private final LedgerRepositoryPort ledgerRepository;
    private final ReconciliationRepositoryPort reconciliationRepository;
    private final ReconciliationEngine reconciliationEngine;
    private final Clock clock;

    public ReconciliationTransactionProcessor(
            BankTransactionRepositoryPort bankTransactionRepository,
            InvoiceRepositoryPort invoiceRepository,
            LedgerRepositoryPort ledgerRepository,
            ReconciliationRepositoryPort reconciliationRepository,
            ReconciliationEngine reconciliationEngine,
            Clock clock
    ) {
        this.bankTransactionRepository = bankTransactionRepository;
        this.invoiceRepository = invoiceRepository;
        this.ledgerRepository = ledgerRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.reconciliationEngine = reconciliationEngine;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SingleTransactionOutcome processSingleTransaction(
            UUID batchId,
            Iso20022MessageType messageType,
            ParsedTransaction parsed
    ) {
        SwissIban accountIban = parsed.accountIban();
        Optional<BankTransaction> existing = bankTransactionRepository
                .findByAccountIbanAndIdempotencyKey(accountIban.value(), parsed.idempotencyKey());
        if (existing.isPresent()) {
            BankTransaction tx = existing.get();
            boolean alreadyProcessedInSameBatch = batchId.equals(tx.batchId());
            return SingleTransactionOutcome.duplicate(tx.id(), alreadyProcessedInSameBatch);
        }

        Instant now = clock.instant();
        BankTransaction tx = new BankTransaction(
                UUID.randomUUID(),
                batchId,
                accountIban,
                parsed.idempotencyKey(),
                messageType,
                parsed.bankTxReference(),
                parsed.endToEndId(),
                parsed.creditDebitIndicator(),
                parsed.reversal(),
                parsed.bookingDate(),
                parsed.valueDate(),
                parsed.amount(),
                parsed.referenceType(),
                parsed.rawReference(),
                parsed.normalizedReference(),
                parsed.debtorName(),
                parsed.debtorIban(),
                parsed.remittanceUnstructured(),
                now,
                parsed.bankTxCode()
        );
        BankTransaction savedTx = bankTransactionRepository.save(tx);

        Optional<Invoice> candidateInvoice = Optional.empty();
        if (savedTx.referenceType() != null
                && savedTx.normalizedReference() != null
                && !savedTx.normalizedReference().isBlank()) {
            candidateInvoice = invoiceRepository.findByReference(
                    savedTx.referenceType(), savedTx.normalizedReference());
        }

        ReconciliationDecision decision = reconciliationEngine.reconcile(savedTx, candidateInvoice, now);

        UUID matchedInvoiceId = null;
        if (decision.updatedInvoice().isPresent()) {
            Invoice updated = invoiceRepository.save(decision.updatedInvoice().get());
            matchedInvoiceId = updated.id();
        } else if (candidateInvoice.isPresent()) {
            matchedInvoiceId = candidateInvoice.get().id();
        }

        UUID journalEntryId = null;
        if (decision.journalEntry().isPresent()) {
            JournalEntry savedEntry = ledgerRepository.save(decision.journalEntry().get());
            journalEntryId = savedEntry.id();
        }

        ReconciliationRecord record = new ReconciliationRecord(
                UUID.randomUUID(),
                savedTx.id(),
                matchedInvoiceId,
                journalEntryId,
                decision.outcome(),
                decision.appliedAmount(),
                decision.overpaymentAmount(),
                decision.suspenseAmount(),
                decision.requiresManualReview(),
                !decision.requiresManualReview(),
                truncate(decision.note(), 280),
                now,
                decision.requiresManualReview() ? null : now,
                0L
        );
        ReconciliationRecord savedRecord = reconciliationRepository.save(record);
        return SingleTransactionOutcome.processed(savedRecord);
    }

    private String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    public record SingleTransactionOutcome(
            boolean duplicate,
            boolean alreadyProcessedInSameBatch,
            UUID existingTxId,
            ReconciliationRecord record
    ) {
        static SingleTransactionOutcome duplicate(UUID existingTxId, boolean alreadyProcessedInSameBatch) {
            return new SingleTransactionOutcome(true, alreadyProcessedInSameBatch, existingTxId, null);
        }

        static SingleTransactionOutcome processed(ReconciliationRecord record) {
            return new SingleTransactionOutcome(false, false, null, record);
        }
    }
}
