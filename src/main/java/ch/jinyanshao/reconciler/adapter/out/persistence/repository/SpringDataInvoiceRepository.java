package ch.jinyanshao.reconciler.adapter.out.persistence.repository;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.InvoiceJpaEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpringDataInvoiceRepository extends JpaRepository<InvoiceJpaEntity, UUID> {

    Optional<InvoiceJpaEntity> findByInvoiceNumber(String invoiceNumber);

    Optional<InvoiceJpaEntity> findByReferenceTypeAndNormalizedReference(
            String referenceType, String normalizedReference);

    List<InvoiceJpaEntity> findByStatusOrderByCreatedAtDesc(String status);

    List<InvoiceJpaEntity> findAllByOrderByCreatedAtDesc();

    boolean existsByInvoiceNumber(String invoiceNumber);

    boolean existsByReferenceTypeAndNormalizedReference(String referenceType, String normalizedReference);
}
