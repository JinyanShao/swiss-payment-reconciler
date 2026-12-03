package ch.jinyanshao.reconciler.application.port.out;

import ch.jinyanshao.reconciler.domain.model.ImportBatch;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ImportBatchRepositoryPort {

    ImportBatch save(ImportBatch batch);

    Optional<ImportBatch> findByFileSha256(String fileSha256);

    Optional<ImportBatch> findById(UUID id);

    List<ImportBatch> findAllOrderByImportedAtDesc();
}
