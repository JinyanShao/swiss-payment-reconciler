package ch.jinyanshao.reconciler.adapter.out.persistence.repository;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.JournalEntryJpaEntity;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpringDataJournalEntryRepository extends JpaRepository<JournalEntryJpaEntity, UUID> {

    Optional<JournalEntryJpaEntity> findFirstByReferenceIdAndEntryTypeOrderByEntryNumberAsc(
            String referenceId, String entryType);

    boolean existsByReversalOfEntryId(UUID reversalOfEntryId);

    List<JournalEntryJpaEntity> findAllByOrderByEntryNumberAsc();

    @Query("""
            SELECT l.accountCode AS accountCode, l.entrySide AS entrySide, SUM(l.amount) AS totalAmount
            FROM JournalLineJpaEntity l
            WHERE l.currency = :currency
            GROUP BY l.accountCode, l.entrySide
            ORDER BY l.accountCode ASC
            """)
    List<AccountSideSumProjection> aggregateBalancesByCurrency(@Param("currency") String currency);

    interface AccountSideSumProjection {
        String getAccountCode();
        String getEntrySide();
        BigDecimal getTotalAmount();
    }
}
