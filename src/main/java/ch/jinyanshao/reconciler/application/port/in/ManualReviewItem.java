package ch.jinyanshao.reconciler.application.port.in;

import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.MatchingCandidate;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import java.util.List;

public record ManualReviewItem(
        ReconciliationRecord record,
        BankTransaction transaction,
        List<MatchingCandidate> suggestions
) {
    public ManualReviewItem {
        suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
    }

    public ManualReviewItem(ReconciliationRecord record, BankTransaction transaction) {
        this(record, transaction, List.of());
    }
}
