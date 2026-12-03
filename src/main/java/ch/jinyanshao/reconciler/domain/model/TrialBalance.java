package ch.jinyanshao.reconciler.domain.model;

import java.math.BigDecimal;
import java.util.List;

public record TrialBalance(
        Currency currency,
        List<AccountBalance> accounts,
        BigDecimal totalDebit,
        BigDecimal totalCredit,
        boolean balanced
) {

    public TrialBalance {
        accounts = List.copyOf(accounts);
    }

    public record AccountBalance(
            AccountCode accountCode,
            String accountName,
            EntrySide normalSide,
            BigDecimal totalDebit,
            BigDecimal totalCredit,
            BigDecimal netBalance
    ) {
    }
}
