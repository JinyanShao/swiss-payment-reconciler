package ch.jinyanshao.reconciler.application.port.out;

import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.TrialBalance;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LedgerRepositoryPort {

    JournalEntry save(JournalEntry entry);

    Optional<JournalEntry> findById(UUID id);

    Optional<JournalEntry> findFirstByReferenceIdAndEntryType(String referenceId, JournalEntryType entryType);

    boolean existsByReversalOfEntryId(UUID originalEntryId);

    List<JournalEntry> findAllOrderByEntryNumberAsc();

    TrialBalance computeTrialBalance(Currency currency);
}
