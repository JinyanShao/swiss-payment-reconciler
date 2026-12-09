package ch.jinyanshao.reconciler.adapter.out.persistence;

import ch.jinyanshao.reconciler.application.port.out.SandboxResetPort;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class SandboxPersistenceAdapter implements SandboxResetPort {

    private final EntityManager entityManager;

    public SandboxPersistenceAdapter(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    @Transactional
    public void resetTransactionalData() {
        entityManager.createNativeQuery(
                "TRUNCATE TABLE reconciliation_records, journal_lines, journal_entries, "
                        + "bank_transactions, import_batches, invoices CASCADE"
        ).executeUpdate();
    }
}
