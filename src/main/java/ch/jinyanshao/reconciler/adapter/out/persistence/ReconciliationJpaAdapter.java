package ch.jinyanshao.reconciler.adapter.out.persistence;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.ReconciliationRecordJpaEntity;
import ch.jinyanshao.reconciler.adapter.out.persistence.repository.SpringDataReconciliationRepository;
import ch.jinyanshao.reconciler.application.port.out.ReconciliationRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.ReconciliationOutcome;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationJpaAdapter implements ReconciliationRepositoryPort {

    private final SpringDataReconciliationRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    public ReconciliationJpaAdapter(SpringDataReconciliationRepository repository) {
        this.repository = repository;
    }

    @Override
    public ReconciliationRecord save(ReconciliationRecord record) {
        ReconciliationRecordJpaEntity existing = entityManager.find(ReconciliationRecordJpaEntity.class, record.id());
        ReconciliationRecordJpaEntity managed;
        if (existing == null) {
            ReconciliationRecordJpaEntity entity = toEntity(record, null);
            entityManager.persist(entity);
            entityManager.flush();
            managed = entity;
        } else {
            // Detach and merge with domain-observed version so JPA @Version blocks double allocation
            entityManager.detach(existing);
            ReconciliationRecordJpaEntity updated = toEntity(record, record.version());
            managed = entityManager.merge(updated);
            entityManager.flush();
        }
        return toDomain(managed);
    }

    @Override
    public Optional<ReconciliationRecord> findById(UUID id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<ReconciliationRecord> findByBankTransactionId(UUID bankTransactionId) {
        return repository.findByBankTransactionId(bankTransactionId).map(this::toDomain);
    }

    @Override
    public List<ReconciliationRecord> findByBatchId(UUID batchId) {
        return repository.findByBatchId(batchId).stream().map(this::toDomain).toList();
    }

    @Override
    public List<ReconciliationRecord> findUnresolvedManualReviewQueue() {
        return repository.findByRequiresManualReviewTrueAndResolvedFalseOrderByCreatedAtAsc()
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public long countUnresolvedManualReviewQueue() {
        return repository.countByRequiresManualReviewTrueAndResolvedFalse();
    }

    private ReconciliationRecordJpaEntity toEntity(ReconciliationRecord record, Long version) {
        return new ReconciliationRecordJpaEntity(
                record.id(),
                record.bankTransactionId(),
                record.invoiceId(),
                record.journalEntryId(),
                record.outcome().name(),
                record.appliedAmount().currency().name(),
                record.appliedAmount().amount(),
                record.overpaymentAmount().amount(),
                record.suspenseAmount().amount(),
                record.requiresManualReview(),
                record.resolved(),
                record.resolutionNote(),
                record.createdAt(),
                record.resolvedAt(),
                record.resolvedBy(),
                version
        );
    }

    private ReconciliationRecord toDomain(ReconciliationRecordJpaEntity entity) {
        Currency currency = Currency.fromCode(entity.getCurrency());
        return new ReconciliationRecord(
                entity.getId(),
                entity.getBankTransactionId(),
                entity.getInvoiceId(),
                entity.getJournalEntryId(),
                ReconciliationOutcome.valueOf(entity.getOutcome()),
                Money.of(entity.getAppliedAmount(), currency),
                Money.of(entity.getOverpaymentAmount(), currency),
                Money.of(entity.getSuspenseAmount(), currency),
                entity.isRequiresManualReview(),
                entity.isResolved(),
                entity.getResolutionNote(),
                entity.getCreatedAt(),
                entity.getResolvedAt(),
                entity.getResolvedBy(),
                entity.getVersion() != null ? entity.getVersion() : 0L
        );
    }
}
