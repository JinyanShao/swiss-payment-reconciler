package ch.jinyanshao.reconciler.adapter.out.persistence.repository;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.BankTransactionJpaEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpringDataBankTransactionRepository extends JpaRepository<BankTransactionJpaEntity, UUID> {

    Optional<BankTransactionJpaEntity> findByAccountIbanAndIdempotencyKey(
            String accountIban, String idempotencyKey);

    List<BankTransactionJpaEntity> findByBatchIdOrderByImportedAtAsc(UUID batchId);
}
