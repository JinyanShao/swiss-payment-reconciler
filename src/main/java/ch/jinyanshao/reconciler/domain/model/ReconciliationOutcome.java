package ch.jinyanshao.reconciler.domain.model;

public enum ReconciliationOutcome {
    MATCHED_EXACT,
    PARTIAL_PAYMENT,
    OVERPAYMENT,
    UNMATCHED_NO_REFERENCE,
    UNMATCHED_INVALID_REFERENCE,
    UNMATCHED_UNKNOWN_REFERENCE,
    UNMATCHED_CURRENCY_MISMATCH,
    UNMATCHED_INVOICE_NOT_PAYABLE,
    IGNORED_NON_CREDIT,
    MANUALLY_RESOLVED;

    public boolean requiresManualReview() {
        return switch (this) {
            case UNMATCHED_NO_REFERENCE,
                 UNMATCHED_INVALID_REFERENCE,
                 UNMATCHED_UNKNOWN_REFERENCE,
                 UNMATCHED_CURRENCY_MISMATCH,
                 UNMATCHED_INVOICE_NOT_PAYABLE -> true;
            default -> false;
        };
    }
}
