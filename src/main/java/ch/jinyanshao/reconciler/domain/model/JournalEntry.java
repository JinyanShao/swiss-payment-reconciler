package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.exception.LedgerImbalanceException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable double-entry accounting journal entry.
 * Enforces hard accounting invariants at construction time:
 * 1. At least two lines.
 * 2. All lines share the entry currency.
 * 3. Total DEBIT strictly equals total CREDIT.
 */
public record JournalEntry(
        UUID id,
        Long entryNumber,
        JournalEntryType entryType,
        String referenceId,
        String description,
        LocalDate postingDate,
        Currency currency,
        UUID reversalOfEntryId,
        Instant createdAt,
        String createdBy,
        List<JournalLine> lines
) {

    public JournalEntry {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(entryType, "entryType must not be null");
        if (referenceId == null || referenceId.isBlank()) {
            throw new DomainValidationException("Journal entry referenceId must not be blank");
        }
        if (description == null || description.isBlank()) {
            throw new DomainValidationException("Journal entry description must not be blank");
        }
        Objects.requireNonNull(postingDate, "postingDate must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        createdBy = normalizeActor(createdBy);
        if (lines == null || lines.size() < 2) {
            throw new LedgerImbalanceException("Double-entry journal entry requires at least two lines");
        }

        lines = List.copyOf(lines);
        Money totalDebit = Money.zero(currency);
        Money totalCredit = Money.zero(currency);

        for (JournalLine line : lines) {
            if (line.amount().currency() != currency) {
                throw new LedgerImbalanceException(
                        "Journal line currency %s does not match entry currency %s"
                                .formatted(line.amount().currency(), currency));
            }
            if (line.side() == EntrySide.DEBIT) {
                totalDebit = totalDebit.add(line.amount());
            } else {
                totalCredit = totalCredit.add(line.amount());
            }
        }

        if (!totalDebit.equals(totalCredit)) {
            throw new LedgerImbalanceException(
                    "Unbalanced journal entry for reference '%s': total DEBIT (%s) != total CREDIT (%s)"
                            .formatted(referenceId, totalDebit, totalCredit));
        }
    }

    public JournalEntry(
            UUID id,
            Long entryNumber,
            JournalEntryType entryType,
            String referenceId,
            String description,
            LocalDate postingDate,
            Currency currency,
            UUID reversalOfEntryId,
            Instant createdAt,
            List<JournalLine> lines
    ) {
        this(id, entryNumber, entryType, referenceId, description, postingDate, currency,
                reversalOfEntryId, createdAt, "system", lines);
    }

    public static JournalEntry create(
            JournalEntryType entryType,
            String referenceId,
            String description,
            LocalDate postingDate,
            Currency currency,
            Instant createdAt,
            List<JournalLine> lines
    ) {
        return new JournalEntry(
                UUID.randomUUID(),
                null,
                entryType,
                referenceId,
                description,
                postingDate,
                currency,
                null,
                createdAt,
                lines
        );
    }

    public JournalEntry createReversal(LocalDate reversalDate, String reason, Instant now) {
        return createReversal(reversalDate, reason, now, "api-operator");
    }

    /**
     * Generates an immutable opposite-side reversal entry referencing this journal entry.
     */
    public JournalEntry createReversal(LocalDate reversalDate, String reason, Instant now, String actor) {
        if (reason == null || reason.isBlank()) {
            throw new DomainValidationException("Reversal reason must not be blank");
        }
        List<JournalLine> reversedLines = lines.stream()
                .map(line -> new JournalLine(
                        UUID.randomUUID(),
                        line.accountCode(),
                        line.side().opposite(),
                        line.amount(),
                        truncate("Reversal: " + line.memo(), 280)))
                .toList();

        return new JournalEntry(
                UUID.randomUUID(),
                null,
                JournalEntryType.REVERSAL,
                referenceId,
                truncate("Reversal of %s: %s".formatted(id, reason.trim()), 280),
                reversalDate,
                currency,
                this.id,
                now,
                normalizeActor(actor),
                reversedLines
        );
    }

    private static String normalizeActor(String actor) {
        if (actor == null || actor.isBlank()) {
            return "system";
        }
        String trimmed = actor.trim();
        return trimmed.length() <= 120 ? trimmed : trimmed.substring(0, 120);
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    public Money totalDebit() {
        return lines.stream()
                .filter(l -> l.side() == EntrySide.DEBIT)
                .map(JournalLine::amount)
                .reduce(Money.zero(currency), Money::add);
    }

    public Money totalCredit() {
        return lines.stream()
                .filter(l -> l.side() == EntrySide.CREDIT)
                .map(JournalLine::amount)
                .reduce(Money.zero(currency), Money::add);
    }
}
