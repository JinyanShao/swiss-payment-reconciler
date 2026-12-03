package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Immutable monetary value object backed exclusively by {@link BigDecimal}.
 * Floating-point constructors are intentionally omitted to eliminate binary rounding drift.
 */
public final class Money implements Comparable<Money> {

    public static final int STANDARD_SCALE = 2;

    private final BigDecimal amount;
    private final Currency currency;

    private Money(BigDecimal amount, Currency currency) {
        this.amount = Objects.requireNonNull(amount, "amount must not be null")
                .setScale(STANDARD_SCALE, RoundingMode.UNNECESSARY);
        this.currency = Objects.requireNonNull(currency, "currency must not be null");
    }

    public static Money of(BigDecimal amount, Currency currency) {
        if (amount == null) {
            throw new DomainValidationException("Monetary amount must not be null");
        }
        if (currency == null) {
            throw new DomainValidationException("Currency must not be null");
        }
        BigDecimal stripped = amount.stripTrailingZeros();
        if (stripped.scale() > STANDARD_SCALE) {
            throw new DomainValidationException(
                    "Monetary amount '%s' exceeds maximum precision of %d decimal places"
                            .formatted(amount.toPlainString(), STANDARD_SCALE));
        }
        return new Money(amount.setScale(STANDARD_SCALE, RoundingMode.UNNECESSARY), currency);
    }

    public static Money of(String amount, Currency currency) {
        if (amount == null || amount.isBlank()) {
            throw new DomainValidationException("Monetary amount string must not be blank");
        }
        try {
            return of(new BigDecimal(amount.trim()), currency);
        } catch (NumberFormatException ex) {
            throw new DomainValidationException("Invalid monetary amount: " + amount, ex);
        }
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO.setScale(STANDARD_SCALE, RoundingMode.UNNECESSARY), currency);
    }

    public BigDecimal amount() {
        return amount;
    }

    public Currency currency() {
        return currency;
    }

    public boolean isZero() {
        return amount.compareTo(BigDecimal.ZERO) == 0;
    }

    public boolean isPositive() {
        return amount.compareTo(BigDecimal.ZERO) > 0;
    }

    public boolean isNegative() {
        return amount.compareTo(BigDecimal.ZERO) < 0;
    }

    public Money add(Money other) {
        requireSameCurrency(other);
        return new Money(this.amount.add(other.amount), this.currency);
    }

    public Money subtract(Money other) {
        requireSameCurrency(other);
        return new Money(this.amount.subtract(other.amount), this.currency);
    }

    public Money min(Money other) {
        requireSameCurrency(other);
        return this.amount.compareTo(other.amount) <= 0 ? this : other;
    }

    public boolean isGreaterThan(Money other) {
        requireSameCurrency(other);
        return this.amount.compareTo(other.amount) > 0;
    }

    public boolean isLessThan(Money other) {
        requireSameCurrency(other);
        return this.amount.compareTo(other.amount) < 0;
    }

    private void requireSameCurrency(Money other) {
        if (other == null) {
            throw new DomainValidationException("Target money must not be null");
        }
        if (this.currency != other.currency) {
            throw new DomainValidationException(
                    "Currency mismatch: cannot combine %s and %s".formatted(this.currency, other.currency));
        }
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return this.amount.compareTo(other.amount);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Money other)) {
            return false;
        }
        return this.currency == other.currency && this.amount.compareTo(other.amount) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(amount.stripTrailingZeros(), currency);
    }

    @Override
    public String toString() {
        return currency.name() + " " + amount.toPlainString();
    }
}
