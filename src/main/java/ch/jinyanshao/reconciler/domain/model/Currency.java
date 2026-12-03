package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import java.util.Locale;

public enum Currency {
    CHF,
    EUR;

    public static Currency fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new DomainValidationException("Currency code is required");
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "CHF" -> CHF;
            case "EUR" -> EUR;
            default -> throw new DomainValidationException(
                    "Unsupported currency '%s'; Swiss QR-Bill and reconciliation support CHF and EUR only"
                            .formatted(code));
        };
    }
}
