package ch.jinyanshao.reconciler.adapter.out.persistence;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.JournalEntryJpaEntity;
import ch.jinyanshao.reconciler.adapter.out.persistence.entity.JournalLineJpaEntity;
import ch.jinyanshao.reconciler.adapter.out.persistence.repository.SpringDataJournalEntryRepository;
import ch.jinyanshao.reconciler.adapter.out.persistence.repository.SpringDataJournalEntryRepository.AccountSideSumProjection;
import ch.jinyanshao.reconciler.application.port.out.LedgerRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.AccountCode;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.EntrySide;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.JournalLine;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.TrialBalance;
import ch.jinyanshao.reconciler.domain.model.TrialBalance.AccountBalance;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class LedgerJpaAdapter implements LedgerRepositoryPort {

    private final SpringDataJournalEntryRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    public LedgerJpaAdapter(SpringDataJournalEntryRepository repository) {
        this.repository = repository;
    }

    @Override
    public JournalEntry save(JournalEntry entry) {
        // Strictly append-only persist; PostgreSQL trigger also blocks UPDATE/DELETE
        JournalEntryJpaEntity entity = new JournalEntryJpaEntity(
                entry.id(),
                entry.entryType().name(),
                entry.referenceId(),
                entry.description(),
                entry.postingDate(),
                entry.currency().name(),
                entry.reversalOfEntryId(),
                entry.createdAt(),
                entry.createdBy()
        );
        for (JournalLine line : entry.lines()) {
            entity.addLine(new JournalLineJpaEntity(
                    line.id(),
                    line.accountCode().code(),
                    line.side().name(),
                    line.amount().amount(),
                    line.amount().currency().name(),
                    line.memo()
            ));
        }
        entityManager.persist(entity);
        entityManager.flush();
        return toDomain(entity);
    }

    @Override
    public Optional<JournalEntry> findById(UUID id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<JournalEntry> findFirstByReferenceIdAndEntryType(
            String referenceId, JournalEntryType entryType) {
        return repository
                .findFirstByReferenceIdAndEntryTypeOrderByEntryNumberAsc(referenceId, entryType.name())
                .map(this::toDomain);
    }

    @Override
    public boolean existsByReversalOfEntryId(UUID originalEntryId) {
        return repository.existsByReversalOfEntryId(originalEntryId);
    }

    @Override
    public List<JournalEntry> findAllOrderByEntryNumberAsc() {
        return repository.findAllByOrderByEntryNumberAsc().stream().map(this::toDomain).toList();
    }

    @Override
    public TrialBalance computeTrialBalance(Currency currency) {
        List<AccountSideSumProjection> sums = repository.aggregateBalancesByCurrency(currency.name());
        Map<AccountCode, BigDecimal> debits = new EnumMap<>(AccountCode.class);
        Map<AccountCode, BigDecimal> credits = new EnumMap<>(AccountCode.class);
        for (AccountCode code : AccountCode.values()) {
            debits.put(code, BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY));
            credits.put(code, BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY));
        }
        for (AccountSideSumProjection row : sums) {
            AccountCode code = AccountCode.fromCode(row.getAccountCode());
            BigDecimal scaled = row.getTotalAmount().setScale(2, RoundingMode.HALF_UP);
            if (EntrySide.DEBIT.name().equals(row.getEntrySide())) {
                debits.put(code, scaled);
            } else {
                credits.put(code, scaled);
            }
        }

        List<AccountBalance> accountBalances = new ArrayList<>();
        BigDecimal grandDebit = BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);
        BigDecimal grandCredit = BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);

        for (AccountCode code : AccountCode.values()) {
            BigDecimal debit = debits.get(code);
            BigDecimal credit = credits.get(code);
            grandDebit = grandDebit.add(debit);
            grandCredit = grandCredit.add(credit);
            BigDecimal net = code.normalSide() == EntrySide.DEBIT
                    ? debit.subtract(credit)
                    : credit.subtract(debit);
            accountBalances.add(new AccountBalance(
                    code,
                    code.displayName(),
                    code.normalSide(),
                    debit,
                    credit,
                    net
            ));
        }

        return new TrialBalance(
                currency,
                accountBalances,
                grandDebit,
                grandCredit,
                grandDebit.compareTo(grandCredit) == 0
        );
    }

    private JournalEntry toDomain(JournalEntryJpaEntity entity) {
        Currency currency = Currency.fromCode(entity.getCurrency());
        List<JournalLine> lines = entity.getLines().stream()
                .map(line -> new JournalLine(
                        line.getId(),
                        AccountCode.fromCode(line.getAccountCode()),
                        EntrySide.valueOf(line.getEntrySide()),
                        Money.of(line.getAmount(), Currency.fromCode(line.getCurrency())),
                        line.getMemo()
                ))
                .toList();
        return new JournalEntry(
                entity.getId(),
                entity.getEntryNumber(),
                JournalEntryType.valueOf(entity.getEntryType()),
                entity.getReferenceId(),
                entity.getDescription(),
                entity.getPostingDate(),
                currency,
                entity.getReversalOfEntryId(),
                entity.getCreatedAt(),
                entity.getCreatedBy(),
                lines
        );
    }
}
