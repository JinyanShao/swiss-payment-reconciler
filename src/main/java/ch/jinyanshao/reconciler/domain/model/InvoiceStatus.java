package ch.jinyanshao.reconciler.domain.model;

public enum InvoiceStatus {
    OPEN,
    PARTIALLY_PAID,
    PAID,
    OVERPAID,
    CANCELLED;

    public boolean isPayable() {
        return this == OPEN || this == PARTIALLY_PAID;
    }
}
