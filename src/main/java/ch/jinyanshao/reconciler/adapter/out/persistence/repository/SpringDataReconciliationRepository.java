package ch.jinyanshao.reconciler.adapter.out.persistence.repository;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.ReconciliationRecordJpaEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpringDataReconciliationRepository extends JpaRepository<ReconciliationRecordJpaEntity, UUID> {

    Optional<ReconciliationRecordJpaEntity> findByBankTransactionId(UUID bankTransactionId);

    @Query("""
            SELECT r FROM ReconciliationRecordJpaEntity r
            JOIN BankTransactionJpaEntity t ON r.bankTransactionId = t.id
            WHERE t.batchId = :batchId
            ORDER BY r.createdAt ASC
            """)
    List<ReconciliationRecordJpaEntity> findByBatchId(@Param("batchId") UUID batchId);

    List<ReconciliationRecordJpaEntity> findByRequiresManualReviewTrueAndResolvedFalseOrderByCreatedAtAsc();

    long countByRequiresManualReviewTrueAndResolvedFalse();
}
