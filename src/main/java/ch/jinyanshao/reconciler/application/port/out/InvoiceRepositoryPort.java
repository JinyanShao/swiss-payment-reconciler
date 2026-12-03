package ch.jinyanshao.reconciler.application.port.out;

import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.InvoiceStatus;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InvoiceRepositoryPort {

    Invoice save(Invoice invoice);

    Optional<Invoice> findById(UUID id);

    Optional<Invoice> findByInvoiceNumber(String invoiceNumber);

    Optional<Invoice> findByReference(ReferenceType referenceType, String normalizedReference);

    List<Invoice> findAll(InvoiceStatus statusFilter);

    boolean existsByInvoiceNumber(String invoiceNumber);

    boolean existsByReference(ReferenceType referenceType, String normalizedReference);
}
