package ch.jinyanshao.reconciler.adapter.out.persistence;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.InvoiceJpaEntity;
import ch.jinyanshao.reconciler.adapter.out.persistence.repository.SpringDataInvoiceRepository;
import ch.jinyanshao.reconciler.application.port.out.InvoiceRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.InvoiceStatus;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.PaymentReference;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class InvoiceJpaAdapter implements InvoiceRepositoryPort {

    private final SpringDataInvoiceRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    public InvoiceJpaAdapter(SpringDataInvoiceRepository repository) {
        this.repository = repository;
    }

    @Override
    public Invoice save(Invoice invoice) {
        InvoiceJpaEntity existing = entityManager.find(InvoiceJpaEntity.class, invoice.id());
        InvoiceJpaEntity managed;
        if (existing == null) {
            InvoiceJpaEntity entity = toEntity(invoice, null);
            entityManager.persist(entity);
            entityManager.flush();
            managed = entity;
        } else {
            // Detach and merge with the domain-observed version so JPA @Version enforces optimistic locking
            entityManager.detach(existing);
            InvoiceJpaEntity updated = toEntity(invoice, invoice.version());
            managed = entityManager.merge(updated);
            entityManager.flush();
        }
        return toDomain(managed);
    }

    @Override
    public Optional<Invoice> findById(UUID id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<Invoice> findByInvoiceNumber(String invoiceNumber) {
        return repository.findByInvoiceNumber(invoiceNumber).map(this::toDomain);
    }

    @Override
    public Optional<Invoice> findByReference(ReferenceType referenceType, String normalizedReference) {
        return repository
                .findByReferenceTypeAndNormalizedReference(referenceType.name(), normalizedReference)
                .map(this::toDomain);
    }

    @Override
    public List<Invoice> findAll(InvoiceStatus statusFilter) {
        List<InvoiceJpaEntity> entities = statusFilter == null
                ? repository.findAllByOrderByCreatedAtDesc()
                : repository.findByStatusOrderByCreatedAtDesc(statusFilter.name());
        return entities.stream().map(this::toDomain).toList();
    }

    @Override
    public boolean existsByInvoiceNumber(String invoiceNumber) {
        return repository.existsByInvoiceNumber(invoiceNumber);
    }

    @Override
    public boolean existsByReference(ReferenceType referenceType, String normalizedReference) {
        return repository.existsByReferenceTypeAndNormalizedReference(referenceType.name(), normalizedReference);
    }

    private InvoiceJpaEntity toEntity(Invoice invoice, Long version) {
        return new InvoiceJpaEntity(
                invoice.id(),
                invoice.invoiceNumber(),
                invoice.creditorIban().value(),
                invoice.creditorAddress().name(),
                invoice.creditorAddress().street(),
                invoice.creditorAddress().houseNumber(),
                invoice.creditorAddress().postalCode(),
                invoice.creditorAddress().town(),
                invoice.creditorAddress().countryCode(),
                invoice.debtorAddress().name(),
                invoice.debtorAddress().street(),
                invoice.debtorAddress().houseNumber(),
                invoice.debtorAddress().postalCode(),
                invoice.debtorAddress().town(),
                invoice.debtorAddress().countryCode(),
                invoice.paymentReference().type().name(),
                invoice.paymentReference().normalizedValue(),
                invoice.totalAmount().currency().name(),
                invoice.totalAmount().amount(),
                invoice.paidAmount().amount(),
                invoice.overpaidAmount().amount(),
                invoice.status().name(),
                invoice.issueDate(),
                invoice.dueDate(),
                invoice.additionalInfo(),
                invoice.createdAt(),
                invoice.updatedAt(),
                version
        );
    }

    private Invoice toDomain(InvoiceJpaEntity entity) {
        Currency currency = Currency.fromCode(entity.getCurrency());
        ReferenceType refType = ReferenceType.valueOf(entity.getReferenceType());
        return new Invoice(
                entity.getId(),
                entity.getInvoiceNumber(),
                SwissIban.of(entity.getCreditorIban()),
                new StructuredAddress(
                        entity.getCreditorName(),
                        entity.getCreditorStreet(),
                        entity.getCreditorHouseNumber(),
                        entity.getCreditorPostalCode(),
                        entity.getCreditorTown(),
                        entity.getCreditorCountry()
                ),
                new StructuredAddress(
                        entity.getDebtorName(),
                        entity.getDebtorStreet(),
                        entity.getDebtorHouseNumber(),
                        entity.getDebtorPostalCode(),
                        entity.getDebtorTown(),
                        entity.getDebtorCountry()
                ),
                PaymentReference.parse(refType, entity.getNormalizedReference()),
                Money.of(entity.getTotalAmount(), currency),
                Money.of(entity.getPaidAmount(), currency),
                Money.of(entity.getOverpaidAmount(), currency),
                InvoiceStatus.valueOf(entity.getStatus()),
                entity.getIssueDate(),
                entity.getDueDate(),
                entity.getAdditionalInfo(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getVersion() != null ? entity.getVersion() : 0L
        );
    }
}
