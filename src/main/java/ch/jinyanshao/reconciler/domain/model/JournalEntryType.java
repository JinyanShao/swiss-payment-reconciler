package ch.jinyanshao.reconciler.domain.model;

public enum JournalEntryType {
    INVOICE_ISSUED,
    PAYMENT_SETTLEMENT,
    PAYMENT_OVERPAYMENT,
    SUSPENSE_RECEIPT,
    MANUAL_ALLOCATION,
    BANK_CHARGE,
    REVERSAL
}
