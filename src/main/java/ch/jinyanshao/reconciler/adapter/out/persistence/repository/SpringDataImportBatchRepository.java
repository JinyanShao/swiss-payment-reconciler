package ch.jinyanshao.reconciler.adapter.out.persistence.repository;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.ImportBatchJpaEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpringDataImportBatchRepository extends JpaRepository<ImportBatchJpaEntity, UUID> {

    Optional<ImportBatchJpaEntity> findByFileSha256(String fileSha256);

    List<ImportBatchJpaEntity> findAllByOrderByImportedAtDesc();

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE ImportBatchJpaEntity b SET b.status = 'IN_PROGRESS' WHERE b.id = :id AND b.status = 'FAILED'")
    int claimFailedBatchForRetry(@Param("id") UUID id);
}
