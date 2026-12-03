package ch.jinyanshao.reconciler.application.port.out;

import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BankTransactionRepositoryPort {

    BankTransaction save(BankTransaction transaction);

    Optional<BankTransaction> findById(UUID id);

    Optional<BankTransaction> findByAccountIbanAndIdempotencyKey(String accountIban, String idempotencyKey);

    List<BankTransaction> findByBatchId(UUID batchId);
}
