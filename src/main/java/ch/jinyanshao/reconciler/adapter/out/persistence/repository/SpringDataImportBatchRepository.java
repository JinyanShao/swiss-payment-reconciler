package ch.jinyanshao.reconciler.adapter.out.persistence.repository;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.ImportBatchJpaEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpringDataImportBatchRepository extends JpaRepository<ImportBatchJpaEntity, UUID> {

    Optional<ImportBatchJpaEntity> findByFileSha256(String fileSha256);

    List<ImportBatchJpaEntity> findAllByOrderByImportedAtDesc();
}
