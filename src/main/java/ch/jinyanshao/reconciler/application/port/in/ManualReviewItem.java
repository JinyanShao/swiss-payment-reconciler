package ch.jinyanshao.reconciler.application.port.in;

import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;

public record ManualReviewItem(
        ReconciliationRecord record,
        BankTransaction transaction
) {
}
