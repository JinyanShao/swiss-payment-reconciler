package ch.jinyanshao.reconciler.adapter.out.persistence;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.ImportBatchJpaEntity;
import ch.jinyanshao.reconciler.adapter.out.persistence.repository.SpringDataImportBatchRepository;
import ch.jinyanshao.reconciler.application.port.out.ImportBatchRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.ImportBatch;
import ch.jinyanshao.reconciler.domain.model.ImportBatchStatus;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ImportBatchJpaAdapter implements ImportBatchRepositoryPort {

    private final SpringDataImportBatchRepository repository;

    public ImportBatchJpaAdapter(SpringDataImportBatchRepository repository) {
        this.repository = repository;
    }

    @Override
    public ImportBatch save(ImportBatch batch) {
        ImportBatchJpaEntity entity = new ImportBatchJpaEntity(
                batch.id(),
                batch.fileName(),
                batch.fileSha256(),
                batch.status().name(),
                batch.messageType().name(),
                batch.messageId(),
                batch.accountIban().value(),
                batch.creationTimestamp(),
                batch.totalEntries(),
                batch.processedEntries(),
                batch.duplicateEntries(),
                batch.importedAt()
        );
        return toDomain(repository.saveAndFlush(entity));
    }

    @Override
    public Optional<ImportBatch> findByFileSha256(String fileSha256) {
        return repository.findByFileSha256(fileSha256).map(this::toDomain);
    }

    @Override
    public Optional<ImportBatch> findById(UUID id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public List<ImportBatch> findAllOrderByImportedAtDesc() {
        return repository.findAllByOrderByImportedAtDesc().stream().map(this::toDomain).toList();
    }

    @Override
    @Transactional
    public boolean claimFailedBatchForRetry(UUID batchId) {
        return repository.claimFailedBatchForRetry(batchId) == 1;
    }

    private ImportBatch toDomain(ImportBatchJpaEntity entity) {
        return new ImportBatch(
                entity.getId(),
                entity.getFileName(),
                entity.getFileSha256(),
                ImportBatchStatus.valueOf(entity.getStatus()),
                Iso20022MessageType.valueOf(entity.getMessageType()),
                entity.getMessageId(),
                SwissIban.of(entity.getAccountIban()),
                entity.getCreationTimestamp(),
                entity.getTotalEntries(),
                entity.getProcessedEntries(),
                entity.getDuplicateEntries(),
                entity.getImportedAt()
        );
    }
}
