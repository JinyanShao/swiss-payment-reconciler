package ch.jinyanshao.reconciler.application.port.in;

import ch.jinyanshao.reconciler.domain.model.ImportBatch;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import java.util.List;

public record ImportReconciliationResult(
        ImportBatch batch,
        boolean idempotentReplay,
        List<ReconciliationRecord> records
) {

    public ImportReconciliationResult {
        records = List.copyOf(records);
    }
}
