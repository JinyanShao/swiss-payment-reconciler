package ch.jinyanshao.reconciler.application.port.out;

import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReconciliationRepositoryPort {

    ReconciliationRecord save(ReconciliationRecord record);

    Optional<ReconciliationRecord> findById(UUID id);

    Optional<ReconciliationRecord> findByBankTransactionId(UUID bankTransactionId);

    List<ReconciliationRecord> findByBatchId(UUID batchId);

    List<ReconciliationRecord> findUnresolvedManualReviewQueue();

    long countUnresolvedManualReviewQueue();
}
