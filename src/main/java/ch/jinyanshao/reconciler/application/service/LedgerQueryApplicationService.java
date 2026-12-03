package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.out.LedgerRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.TrialBalance;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerQueryApplicationService {

    private final LedgerRepositoryPort ledgerRepository;

    public LedgerQueryApplicationService(LedgerRepositoryPort ledgerRepository) {
        this.ledgerRepository = ledgerRepository;
    }

    @Transactional(readOnly = true)
    public List<JournalEntry> listJournalEntries() {
        return ledgerRepository.findAllOrderByEntryNumberAsc();
    }

    @Transactional(readOnly = true)
    public TrialBalance getTrialBalance(Currency currency) {
        return ledgerRepository.computeTrialBalance(currency);
    }
}
