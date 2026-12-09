package ch.jinyanshao.reconciler.domain.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Ranked candidate invoice suggested for resolving an unmatched incoming bank receipt.
 */
public record MatchingCandidate(
        UUID invoiceId,
        String invoiceNumber,
        String debtorName,
        Currency currency,
        BigDecimal remainingAmount,
        LocalDate dueDate,
        int confidenceScore,
        List<String> matchReasons
) {

    public MatchingCandidate {
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        Objects.requireNonNull(invoiceNumber, "invoiceNumber must not be null");
        Objects.requireNonNull(debtorName, "debtorName must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(remainingAmount, "remainingAmount must not be null");
        Objects.requireNonNull(dueDate, "dueDate must not be null");
        if (confidenceScore < 0 || confidenceScore > 100) {
            throw new IllegalArgumentException("confidenceScore must be between 0 and 100");
        }
        matchReasons = matchReasons == null ? List.of() : List.copyOf(matchReasons);
    }
}
