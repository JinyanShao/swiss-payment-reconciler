package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.in.ImportReconciliationResult;
import ch.jinyanshao.reconciler.application.port.out.BankTransactionRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.ImportBatchRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.Iso20022ParserPort;
import ch.jinyanshao.reconciler.application.port.out.ReconciliationRepositoryPort;
import ch.jinyanshao.reconciler.application.service.ReconciliationTransactionProcessor.SingleTransactionOutcome;
import ch.jinyanshao.reconciler.domain.exception.DuplicateResourceException;
import ch.jinyanshao.reconciler.domain.exception.Iso20022ParsingException;
import ch.jinyanshao.reconciler.domain.exception.ResourceNotFoundException;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.ImportBatch;
import ch.jinyanshao.reconciler.domain.model.ImportBatchStatus;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage;
import ch.jinyanshao.reconciler.domain.model.ParsedBankMessage.ParsedTransaction;
import ch.jinyanshao.reconciler.domain.model.ReconciliationOutcome;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReconciliationApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T08:00:00Z");
    private static final SwissIban IBAN = SwissIban.of("CH4431999123000889012");

    private final Iso20022ParserPort parser = mock(Iso20022ParserPort.class);
    private final ImportBatchRepositoryPort batchRepo = mock(ImportBatchRepositoryPort.class);
    private final BankTransactionRepositoryPort txRepo = mock(BankTransactionRepositoryPort.class);
    private final ReconciliationRepositoryPort reconRepo = mock(ReconciliationRepositoryPort.class);
    private final ReconciliationTransactionProcessor processor = mock(ReconciliationTransactionProcessor.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final ReconciliationApplicationService service = new ReconciliationApplicationService(
            parser, batchRepo, txRepo, reconRepo, processor,
            meterRegistry, Clock.fixed(NOW, ZoneOffset.UTC), 2
    );

    @Test
    @DisplayName("Rejects concurrent upload when matching SHA-256 batch is IN_PROGRESS")
    void rejectsInProgressBatch() {
        ImportBatch inProgress = new ImportBatch(
                UUID.randomUUID(), "a.xml", "0".repeat(64), ImportBatchStatus.IN_PROGRESS,
                Iso20022MessageType.CAMT_054_001_08, "M1", IBAN, NOW, 1, 0, 0, NOW);
        when(batchRepo.findByFileSha256(any())).thenReturn(Optional.of(inProgress));

        assertThatThrownBy(() -> service.importAndReconcile("a.xml", "<xml/>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("in progress");
    }

    @Test
    @DisplayName("Marks batch FAILED when optimistic lock retries exhaust, and resumes FAILED batch cleanly")
    void marksFailedOnExhaustedLockAndResumesOnRetry() {
        byte[] payload = "<doc/>".getBytes(StandardCharsets.UTF_8);
        ParsedTransaction parsedTx = sampleTx();
        ParsedBankMessage parsedMsg = new ParsedBankMessage(
                Iso20022MessageType.CAMT_054_001_08, "M2", IBAN, NOW, List.of(parsedTx));
        when(parser.parse(payload)).thenReturn(parsedMsg);
        when(batchRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // 1st run: fails after 2 attempts (1 initial + 1 retry) -> batch persisted as FAILED
        when(batchRepo.findByFileSha256(any())).thenReturn(Optional.empty());
        when(processor.processSingleTransaction(any(), any(), any()))
                .thenThrow(new OptimisticLockingFailureException("lock conflict"));

        assertThatThrownBy(() -> service.importAndReconcile("batch.xml", payload))
                .isInstanceOf(OptimisticLockingFailureException.class);

        assertThat(meterRegistry.get("reconciler.optimistic_lock.conflicts").counter().count()).isEqualTo(2.0);
        assertThat(meterRegistry.get("reconciler.optimistic_lock.retries").counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("reconciler.optimistic_lock.exhausted").counter().count()).isEqualTo(1.0);

        // 2nd run: atomically claims FAILED batch and resumes cleanly without double-counting
        UUID failedId = UUID.randomUUID();
        ImportBatch failedBatch = new ImportBatch(
                failedId, "batch.xml", "1".repeat(64), ImportBatchStatus.FAILED,
                Iso20022MessageType.CAMT_054_001_08, "M2", IBAN, NOW, 2, 1, 0, NOW);
        ParsedTransaction tx1 = sampleTx();
        ParsedTransaction tx2 = new ParsedTransaction(
                IBAN, "REF:TX-2", "TX-2", null, CreditDebitIndicator.CRDT, false,
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2),
                Money.of("50.00", Currency.CHF), null, null, null, null, null, null);
        when(parser.parse(payload)).thenReturn(new ParsedBankMessage(
                Iso20022MessageType.CAMT_054_001_08, "M2", IBAN, NOW, List.of(tx1, tx2)));
        ReconciliationRecord rec = new ReconciliationRecord(
                UUID.randomUUID(), UUID.randomUUID(), null, null,
                ReconciliationOutcome.MATCHED_EXACT,
                Money.of("50.00", Currency.CHF), Money.zero(Currency.CHF), Money.zero(Currency.CHF),
                false, true, "ok", NOW, NOW, 0L);

        when(batchRepo.findByFileSha256(any())).thenReturn(Optional.of(failedBatch));
        when(batchRepo.claimFailedBatchForRetry(failedId)).thenReturn(true);
        doReturn(SingleTransactionOutcome.duplicate(UUID.randomUUID(), true))
                .doReturn(SingleTransactionOutcome.processed(rec))
                .when(processor).processSingleTransaction(any(), any(), any());
        when(reconRepo.findByBatchId(failedId)).thenReturn(List.of(rec));

        ImportReconciliationResult resumed = service.importAndReconcile("batch.xml", payload);
        assertThat(resumed.idempotentReplay()).isFalse();
        assertThat(resumed.batch().status()).isEqualTo(ImportBatchStatus.COMPLETED);
        assertThat(resumed.batch().processedEntries()).isEqualTo(2);
        assertThat(resumed.batch().duplicateEntries()).isEqualTo(0);

        // Concurrent FAILED batch retry rejected when atomic CAS claim returns false
        when(batchRepo.claimFailedBatchForRetry(failedId)).thenReturn(false);
        assertThatThrownBy(() -> service.importAndReconcile("batch.xml", payload))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("in progress");
    }

    @Test
    @DisplayName("Counts intra-batch duplicate transactions as duplicate on both fresh import and FAILED resume")
    void countsIntraBatchDuplicatesCorrectly() {
        byte[] payload = "<intra-dup/>".getBytes(StandardCharsets.UTF_8);
        ParsedTransaction tx1 = sampleTx();
        ParsedTransaction tx1Dup = sampleTx();
        ParsedTransaction tx2 = new ParsedTransaction(
                IBAN, "REF:TX-2", "TX-2", null, CreditDebitIndicator.CRDT, false,
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2),
                Money.of("50.00", Currency.CHF), null, null, null, null, null, null);
        when(parser.parse(payload)).thenReturn(new ParsedBankMessage(
                Iso20022MessageType.CAMT_054_001_08, "M-INTRA", IBAN, NOW, List.of(tx1, tx1Dup, tx2)));
        when(batchRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ReconciliationRecord rec1 = new ReconciliationRecord(
                UUID.randomUUID(), UUID.randomUUID(), null, null,
                ReconciliationOutcome.MATCHED_EXACT,
                Money.of("100.00", Currency.CHF), Money.zero(Currency.CHF), Money.zero(Currency.CHF),
                false, true, "ok", NOW, NOW, 0L);
        ReconciliationRecord rec2 = new ReconciliationRecord(
                UUID.randomUUID(), UUID.randomUUID(), null, null,
                ReconciliationOutcome.MATCHED_EXACT,
                Money.of("50.00", Currency.CHF), Money.zero(Currency.CHF), Money.zero(Currency.CHF),
                false, true, "ok", NOW, NOW, 0L);

        // Fresh run: [tx1, tx1, tx2] -> processed=2, duplicate=1, total=3
        when(batchRepo.findByFileSha256(any())).thenReturn(Optional.empty());
        doReturn(SingleTransactionOutcome.processed(rec1))
                .doReturn(SingleTransactionOutcome.processed(rec2))
                .when(processor).processSingleTransaction(any(), any(), any());
        when(reconRepo.findByBatchId(any())).thenReturn(List.of(rec1, rec2));

        ImportReconciliationResult fresh = service.importAndReconcile("intra.xml", payload);
        assertThat(fresh.batch().totalEntries()).isEqualTo(3);
        assertThat(fresh.batch().processedEntries()).isEqualTo(2);
        assertThat(fresh.batch().duplicateEntries()).isEqualTo(1);
        assertThat(meterRegistry.get("reconciler.transactions.duplicate").counter().count()).isEqualTo(1.0);

        // Resumed FAILED batch run: tx1 already committed by same batch, tx1 repeated inside file, tx2 new
        UUID failedId = UUID.randomUUID();
        ImportBatch failedBatch = new ImportBatch(
                failedId, "intra.xml", "3".repeat(64), ImportBatchStatus.FAILED,
                Iso20022MessageType.CAMT_054_001_08, "M-INTRA", IBAN, NOW, 3, 1, 1, NOW);
        when(batchRepo.findByFileSha256(any())).thenReturn(Optional.of(failedBatch));
        when(batchRepo.claimFailedBatchForRetry(failedId)).thenReturn(true);
        doReturn(SingleTransactionOutcome.duplicate(UUID.randomUUID(), true))
                .doReturn(SingleTransactionOutcome.processed(rec2))
                .when(processor).processSingleTransaction(any(), any(), any());

        ImportReconciliationResult resumed = service.importAndReconcile("intra.xml", payload);
        assertThat(resumed.batch().totalEntries()).isEqualTo(3);
        assertThat(resumed.batch().processedEntries()).isEqualTo(2);
        assertThat(resumed.batch().duplicateEntries()).isEqualTo(1);
        assertThat(meterRegistry.get("reconciler.transactions.duplicate").counter().count()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("Rethrows non-duplicate DataIntegrityViolationException instead of swallowing as duplicate")
    void rethrowsRealDataIntegrityFailure() {
        byte[] payload = "<doc2/>".getBytes(StandardCharsets.UTF_8);
        ParsedTransaction parsedTx = sampleTx();
        when(batchRepo.findByFileSha256(any())).thenReturn(Optional.empty());
        when(parser.parse(payload)).thenReturn(new ParsedBankMessage(
                Iso20022MessageType.CAMT_054_001_08, "M3", IBAN, NOW, List.of(parsedTx)));
        when(batchRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(processor.processSingleTransaction(any(), any(), any()))
                .thenThrow(new DataIntegrityViolationException("column length exceeded"));
        when(txRepo.findByAccountIbanAndIdempotencyKey(any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.importAndReconcile(" ", payload))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Batch query methods return batches and throw 404 for unknown batch ID")
    void batchQueryMethods() {
        UUID batchId = UUID.randomUUID();
        ImportBatch batch = new ImportBatch(
                batchId, "b.xml", "2".repeat(64), ImportBatchStatus.COMPLETED,
                Iso20022MessageType.CAMT_053_001_08, "M4", IBAN, NOW, 0, 0, 0, NOW);
        when(batchRepo.findAllOrderByImportedAtDesc()).thenReturn(List.of(batch));
        when(batchRepo.findById(batchId)).thenReturn(Optional.of(batch));
        when(reconRepo.findByBatchId(batchId)).thenReturn(List.of());

        assertThat(service.listBatches()).hasSize(1);
        assertThat(service.getBatchDetails(batchId).batch().id()).isEqualTo(batchId);

        UUID unknown = UUID.randomUUID();
        when(batchRepo.findById(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getBatchDetails(unknown))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("Parser rejection leaves batches, transactions, invoices, and ledger completely untouched")
    void parserRejectionWritesNoDatabaseState() {
        byte[] badPayload = "<malformed-batch/>".getBytes(StandardCharsets.UTF_8);
        when(batchRepo.findByFileSha256(any())).thenReturn(Optional.empty());
        when(parser.parse(badPayload)).thenThrow(new Iso20022ParsingException("missing mandatory <TxDtls>/<Amt>"));

        assertThatThrownBy(() -> service.importAndReconcile("bad-batch.xml", badPayload))
                .isInstanceOf(Iso20022ParsingException.class)
                .hasMessageContaining("<TxDtls>/<Amt>");

        verify(batchRepo, never()).save(any());
        verify(processor, never()).processSingleTransaction(any(), any(), any());
    }

    private ParsedTransaction sampleTx() {
        return new ParsedTransaction(
                IBAN, "REF:TX-1", "TX-1", null, CreditDebitIndicator.CRDT, false,
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2),
                Money.of("100.00", Currency.CHF), null, null, null, null, null, null);
    }
}
