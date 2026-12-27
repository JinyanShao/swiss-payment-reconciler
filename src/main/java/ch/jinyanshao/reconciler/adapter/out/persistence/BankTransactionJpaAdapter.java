package ch.jinyanshao.reconciler.adapter.out.persistence;

import ch.jinyanshao.reconciler.adapter.out.persistence.entity.BankTransactionJpaEntity;
import ch.jinyanshao.reconciler.adapter.out.persistence.repository.SpringDataBankTransactionRepository;
import ch.jinyanshao.reconciler.application.port.out.BankTransactionRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class BankTransactionJpaAdapter implements BankTransactionRepositoryPort {

    private final SpringDataBankTransactionRepository repository;

    public BankTransactionJpaAdapter(SpringDataBankTransactionRepository repository) {
        this.repository = repository;
    }

    @Override
    public BankTransaction save(BankTransaction tx) {
        BankTransactionJpaEntity entity = new BankTransactionJpaEntity(
                tx.id(),
                tx.batchId(),
                tx.accountIban().value(),
                tx.idempotencyKey(),
                tx.messageType().name(),
                tx.bankTxReference(),
                tx.endToEndId(),
                tx.creditDebitIndicator().name(),
                tx.reversal(),
                tx.bookingDate(),
                tx.valueDate(),
                tx.amount().currency().name(),
                tx.amount().amount(),
                tx.referenceType() != null ? tx.referenceType().name() : null,
                tx.rawReference(),
                tx.normalizedReference(),
                tx.debtorName(),
                tx.debtorIban(),
                tx.remittanceUnstructured(),
                tx.bankTxCode(),
                tx.importedAt()
        );
        return toDomain(repository.saveAndFlush(entity));
    }

    @Override
    public Optional<BankTransaction> findById(UUID id) {
        return repository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<BankTransaction> findByAccountIbanAndIdempotencyKey(String accountIban, String idempotencyKey) {
        return repository.findByAccountIbanAndIdempotencyKey(accountIban, idempotencyKey).map(this::toDomain);
    }

    @Override
    public List<BankTransaction> findByBatchId(UUID batchId) {
        return repository.findByBatchIdOrderByImportedAtAsc(batchId).stream().map(this::toDomain).toList();
    }

    private BankTransaction toDomain(BankTransactionJpaEntity entity) {
        Currency currency = Currency.fromCode(entity.getCurrency());
        return new BankTransaction(
                entity.getId(),
                entity.getBatchId(),
                SwissIban.of(entity.getAccountIban()),
                entity.getIdempotencyKey(),
                Iso20022MessageType.valueOf(entity.getMessageType()),
                entity.getBankTxReference(),
                entity.getEndToEndId(),
                CreditDebitIndicator.valueOf(entity.getCreditDebitIndicator()),
                entity.isReversal(),
                entity.getBookingDate(),
                entity.getValueDate(),
                Money.of(entity.getAmount(), currency),
                entity.getReferenceType() != null ? ReferenceType.valueOf(entity.getReferenceType()) : null,
                entity.getRawReference(),
                entity.getNormalizedReference(),
                entity.getDebtorName(),
                entity.getDebtorIban(),
                entity.getRemittanceUnstructured(),
                entity.getImportedAt(),
                entity.getBankTxCode()
        );
    }
}
