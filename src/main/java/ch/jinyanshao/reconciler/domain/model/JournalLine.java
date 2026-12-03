package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import java.util.Objects;
import java.util.UUID;

public record JournalLine(
        UUID id,
        AccountCode accountCode,
        EntrySide side,
        Money amount,
        String memo
) {

    public JournalLine {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(accountCode, "accountCode must not be null");
        Objects.requireNonNull(side, "side must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        if (!amount.isPositive()) {
            throw new DomainValidationException(
                    "Journal line amount must be strictly positive, got: " + amount);
        }
        memo = memo == null ? "" : memo.trim();
    }

    public static JournalLine debit(AccountCode accountCode, Money amount, String memo) {
        return new JournalLine(UUID.randomUUID(), accountCode, EntrySide.DEBIT, amount, memo);
    }

    public static JournalLine credit(AccountCode accountCode, Money amount, String memo) {
        return new JournalLine(UUID.randomUUID(), accountCode, EntrySide.CREDIT, amount, memo);
    }
}
