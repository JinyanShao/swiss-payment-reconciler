package ch.jinyanshao.reconciler.domain.model;

public enum JournalEntryType {
    INVOICE_ISSUED,
    PAYMENT_SETTLEMENT,
    PAYMENT_OVERPAYMENT,
    SUSPENSE_RECEIPT,
    MANUAL_ALLOCATION,
    BANK_CHARGE,
    REVERSAL;

    /**
     * Only standalone GL postings that do not own invoice receivable or suspense sub-ledger state
     * may be reversed directly via the raw ledger reversal endpoint.
     */
    public boolean supportsDirectGlReversal() {
        return this == BANK_CHARGE;
    }
}
