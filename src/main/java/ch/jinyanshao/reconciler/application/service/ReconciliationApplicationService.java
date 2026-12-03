package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.in.ImportReconciliationResult;
import ch.jinyanshao.reconciler.application.port.out.BankTransactionRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.ImportBatchRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.Iso20022ParserPort;
import ch.jinyanshao.reconciler.application.port.out.ReconciliationRepositoryPort;
import ch.jinyanshao.reconciler.application.service.ReconciliationTransactionProcessor.SingleTransactionOutcome;
import ch.jinyanshao.reconciler.domain.exception.DuplicateResourceException;
import ch.jinyanshao.reconciler.domain.exception.ResourceNotFoundException;
import ch.jinyanshao.reconciler.domain.model.ImportBatch;
import ch.jinyanshao.reconciler.domain.model.ImportBatchStatus;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage.ParsedTransaction;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.OptimisticLockException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReconciliationApplicationService {

    private final Iso20022ParserPort iso20022Parser;
    private final ImportBatchRepositoryPort importBatchRepository;
    private final BankTransactionRepositoryPort bankTransactionRepository;
    private final ReconciliationRepositoryPort reconciliationRepository;
    private final ReconciliationTransactionProcessor txProcessor;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final int maxOptimisticLockRetries;

    public ReconciliationApplicationService(
            Iso20022ParserPort iso20022Parser,
            ImportBatchRepositoryPort importBatchRepository,
            BankTransactionRepositoryPort bankTransactionRepository,
            ReconciliationRepositoryPort reconciliationRepository,
            ReconciliationTransactionProcessor txProcessor,
            MeterRegistry meterRegistry,
            Clock clock,
            @Value("${reconciler.concurrency.optimistic-lock-max-retries:5}") int maxOptimisticLockRetries
    ) {
        this.iso20022Parser = iso20022Parser;
        this.importBatchRepository = importBatchRepository;
        this.bankTransactionRepository = bankTransactionRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.txProcessor = txProcessor;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        this.maxOptimisticLockRetries = Math.max(1, maxOptimisticLockRetries);
    }

    public ImportReconciliationResult importAndReconcile(String fileName, byte[] xmlPayload) {
        String safeFileName = sanitizeFileName(fileName);
        String fileSha256 = sha256Hex(xmlPayload != null ? xmlPayload : new byte[0]);

        Optional<ImportBatch> existingOpt = importBatchRepository.findByFileSha256(fileSha256);
        ImportBatch activeBatch = null;
        if (existingOpt.isPresent()) {
            ImportBatch existing = existingOpt.get();
            if (existing.status() == ImportBatchStatus.COMPLETED) {
                meterRegistry.counter("reconciler.imports.replay").increment();
                List<ReconciliationRecord> existingRecords = reconciliationRepository.findByBatchId(existing.id());
                return new ImportReconciliationResult(existing, true, existingRecords);
            }
            if (existing.status() == ImportBatchStatus.IN_PROGRESS) {
                throw new DuplicateResourceException(
                        "Import batch with matching SHA-256 fingerprint is currently in progress");
            }
            // Previous FAILED batch: resume safely via transaction-level idempotency
            activeBatch = new ImportBatch(
                    existing.id(),
                    existing.fileName(),
                    existing.fileSha256(),
                    ImportBatchStatus.IN_PROGRESS,
                    existing.messageType(),
                    existing.messageId(),
                    existing.accountIban(),
                    existing.creationTimestamp(),
                    existing.totalEntries(),
                    existing.processedEntries(),
                    existing.duplicateEntries(),
                    existing.importedAt()
            );
        }

        ParsedBankMessage parsedMessage = iso20022Parser.parse(xmlPayload);
        Instant now = clock.instant();

        if (activeBatch == null) {
            ImportBatch initialBatch = new ImportBatch(
                    UUID.randomUUID(),
                    safeFileName,
                    fileSha256,
                    ImportBatchStatus.IN_PROGRESS,
                    parsedMessage.messageType(),
                    parsedMessage.messageId(),
                    parsedMessage.primaryAccountIban(),
                    parsedMessage.creationTimestamp(),
                    parsedMessage.transactions().size(),
                    0,
                    0,
                    now
            );
            try {
                activeBatch = importBatchRepository.save(initialBatch);
            } catch (DataIntegrityViolationException concurrentUpload) {
                ImportBatch concurrent = importBatchRepository.findByFileSha256(fileSha256)
                        .orElseThrow(() -> concurrentUpload);
                if (concurrent.status() == ImportBatchStatus.COMPLETED) {
                    meterRegistry.counter("reconciler.imports.replay").increment();
                    return new ImportReconciliationResult(
                            concurrent, true, reconciliationRepository.findByBatchId(concurrent.id()));
                }
                throw new DuplicateResourceException(
                        "Concurrent import batch with identical SHA-256 is already in progress");
            }
        } else {
            activeBatch = importBatchRepository.save(activeBatch);
        }

        int processedCount = activeBatch.processedEntries();
        int duplicateCount = activeBatch.duplicateEntries();
        List<ReconciliationRecord> newlyProcessed = new ArrayList<>();

        try {
            for (ParsedTransaction parsedTx : parsedMessage.transactions()) {
                SingleTransactionOutcome outcome = processWithOptimisticLockRetry(
                        activeBatch.id(),
                        parsedMessage,
                        parsedTx
                );
                if (outcome.duplicate()) {
                    duplicateCount++;
                    meterRegistry.counter("reconciler.transactions.duplicate").increment();
                } else {
                    processedCount++;
                    ReconciliationRecord rec = outcome.record();
                    newlyProcessed.add(rec);
                    meterRegistry.counter(
                            "reconciler.transactions.processed",
                            "outcome",
                            rec.outcome().name()
                    ).increment();
                }
            }

            ImportBatch completedBatch = new ImportBatch(
                    activeBatch.id(),
                    activeBatch.fileName(),
                    activeBatch.fileSha256(),
                    ImportBatchStatus.COMPLETED,
                    activeBatch.messageType(),
                    activeBatch.messageId(),
                    activeBatch.accountIban(),
                    activeBatch.creationTimestamp(),
                    parsedMessage.transactions().size(),
                    processedCount,
                    duplicateCount,
                    activeBatch.importedAt()
            );
            ImportBatch savedBatch = importBatchRepository.save(completedBatch);
            meterRegistry.counter(
                    "reconciler.imports.completed",
                    "message_type",
                    savedBatch.messageType().name()
            ).increment();

            List<ReconciliationRecord> allBatchRecords = reconciliationRepository.findByBatchId(savedBatch.id());
            return new ImportReconciliationResult(
                    savedBatch,
                    false,
                    allBatchRecords.isEmpty() ? newlyProcessed : allBatchRecords
            );
        } catch (RuntimeException ex) {
            ImportBatch failedBatch = new ImportBatch(
                    activeBatch.id(),
                    activeBatch.fileName(),
                    activeBatch.fileSha256(),
                    ImportBatchStatus.FAILED,
                    activeBatch.messageType(),
                    activeBatch.messageId(),
                    activeBatch.accountIban(),
                    activeBatch.creationTimestamp(),
                    parsedMessage.transactions().size(),
                    processedCount,
                    duplicateCount,
                    activeBatch.importedAt()
            );
            importBatchRepository.save(failedBatch);
            throw ex;
        }
    }

    private SingleTransactionOutcome processWithOptimisticLockRetry(
            UUID batchId,
            ParsedBankMessage parsedMessage,
            ParsedTransaction parsedTx
    ) {
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return txProcessor.processSingleTransaction(
                        batchId,
                        parsedMessage.messageType(),
                        parsedTx
                );
            } catch (OptimisticLockingFailureException
                     | OptimisticLockException
                     | PessimisticLockingFailureException lockEx) {
                meterRegistry.counter("reconciler.optimistic_lock.retries").increment();
                if (attempt >= maxOptimisticLockRetries) {
                    throw lockEx;
                }
                backoffJitter(attempt);
            } catch (DataIntegrityViolationException integrityEx) {
                // Only classify as duplicate when the (account_iban, idempotency_key) row actually exists
                boolean confirmedDuplicate = bankTransactionRepository
                        .findByAccountIbanAndIdempotencyKey(
                                parsedTx.accountIban().value(),
                                parsedTx.idempotencyKey())
                        .isPresent();
                if (confirmedDuplicate) {
                    return SingleTransactionOutcome.duplicate(null);
                }
                throw integrityEx;
            }
        }
    }

    private void backoffJitter(int attempt) {
        long sleepMs = ThreadLocalRandom.current().nextLong(5L * attempt, 15L * attempt + 1);
        try {
            Thread.sleep(sleepMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Transactional(readOnly = true)
    public List<ImportBatch> listBatches() {
        return importBatchRepository.findAllOrderByImportedAtDesc();
    }

    @Transactional(readOnly = true)
    public ImportReconciliationResult getBatchDetails(UUID batchId) {
        ImportBatch batch = importBatchRepository.findById(batchId)
                .orElseThrow(() -> new ResourceNotFoundException("Import batch not found: " + batchId));
        List<ReconciliationRecord> records = reconciliationRepository.findByBatchId(batchId);
        return new ImportReconciliationResult(batch, false, records);
    }

    private String sanitizeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "upload.xml";
        }
        String trimmed = fileName.trim();
        return trimmed.length() <= 255 ? trimmed : trimmed.substring(0, 255);
    }

    private String sha256Hex(byte[] payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(payload));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
