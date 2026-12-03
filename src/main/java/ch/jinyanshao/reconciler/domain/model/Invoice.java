package ch.jinyanshao.reconciler.domain.model;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.exception.InvalidInvoiceStateException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * Swiss invoice aggregate root enforcing SIX QR-Bill IBAN/reference compatibility
 * and deterministic settlement state transitions.
 */
public final class Invoice {

    private final UUID id;
    private final String invoiceNumber;
    private final SwissIban creditorIban;
    private final StructuredAddress creditorAddress;
    private final StructuredAddress debtorAddress;
    private final PaymentReference paymentReference;
    private final Money totalAmount;
    private final Money paidAmount;
    private final Money overpaidAmount;
    private final InvoiceStatus status;
    private final LocalDate issueDate;
    private final LocalDate dueDate;
    private final String additionalInfo;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final long version;

    public Invoice(
            UUID id,
            String invoiceNumber,
            SwissIban creditorIban,
            StructuredAddress creditorAddress,
            StructuredAddress debtorAddress,
            PaymentReference paymentReference,
            Money totalAmount,
            Money paidAmount,
            Money overpaidAmount,
            InvoiceStatus status,
            LocalDate issueDate,
            LocalDate dueDate,
            String additionalInfo,
            Instant createdAt,
            Instant updatedAt,
            long version
    ) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        if (invoiceNumber == null || invoiceNumber.isBlank()) {
            throw new DomainValidationException("Invoice number must not be blank");
        }
        this.invoiceNumber = invoiceNumber.trim();
        this.creditorIban = Objects.requireNonNull(creditorIban, "creditorIban must not be null");
        this.creditorAddress = Objects.requireNonNull(creditorAddress, "creditorAddress must not be null");
        this.debtorAddress = Objects.requireNonNull(debtorAddress, "debtorAddress must not be null");
        this.paymentReference = Objects.requireNonNull(paymentReference, "paymentReference must not be null");
        validateIbanAndReferenceCompatibility(creditorIban, paymentReference);

        this.totalAmount = Objects.requireNonNull(totalAmount, "totalAmount must not be null");
        if (!totalAmount.isPositive()) {
            throw new DomainValidationException("Invoice total amount must be strictly positive");
        }
        this.paidAmount = Objects.requireNonNull(paidAmount, "paidAmount must not be null");
        this.overpaidAmount = Objects.requireNonNull(overpaidAmount, "overpaidAmount must not be null");
        if (paidAmount.currency() != totalAmount.currency() || overpaidAmount.currency() != totalAmount.currency()) {
            throw new DomainValidationException("Invoice monetary fields must share the same currency");
        }
        if (paidAmount.isNegative() || overpaidAmount.isNegative()) {
            throw new DomainValidationException("Paid and overpaid amounts must not be negative");
        }

        this.status = Objects.requireNonNull(status, "status must not be null");
        this.issueDate = Objects.requireNonNull(issueDate, "issueDate must not be null");
        this.dueDate = Objects.requireNonNull(dueDate, "dueDate must not be null");
        if (dueDate.isBefore(issueDate)) {
            throw new DomainValidationException("Invoice dueDate must not precede issueDate");
        }
        if (additionalInfo != null && additionalInfo.trim().length() > 140) {
            throw new DomainValidationException("QR-Bill additionalInfo exceeds 140 characters");
        }
        this.additionalInfo = additionalInfo == null || additionalInfo.isBlank() ? null : additionalInfo.trim();
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        this.version = version;
    }

    public static Invoice issue(
            String invoiceNumber,
            SwissIban creditorIban,
            StructuredAddress creditorAddress,
            StructuredAddress debtorAddress,
            PaymentReference paymentReference,
            Money totalAmount,
            LocalDate issueDate,
            LocalDate dueDate,
            String additionalInfo,
            Instant now
    ) {
        Currency currency = totalAmount.currency();
        return new Invoice(
                UUID.randomUUID(),
                invoiceNumber,
                creditorIban,
                creditorAddress,
                debtorAddress,
                paymentReference,
                totalAmount,
                Money.zero(currency),
                Money.zero(currency),
                InvoiceStatus.OPEN,
                issueDate,
                dueDate,
                additionalInfo,
                now,
                now,
                0L
        );
    }

    private static void validateIbanAndReferenceCompatibility(SwissIban iban, PaymentReference ref) {
        if (iban.isQrIban() && ref.type() != ReferenceType.QRR) {
            throw new DomainValidationException(
                    "SIX QR-Bill violation: QR-IBAN (%s) requires a QRR reference, not %s"
                            .formatted(iban.value(), ref.type()));
        }
        if (!iban.isQrIban() && ref.type() == ReferenceType.QRR) {
            throw new DomainValidationException(
                    "SIX QR-Bill violation: QRR reference requires a QR-IBAN (IID 30000-31999), got standard IBAN %s"
                            .formatted(iban.value()));
        }
    }

    public Money remainingAmount() {
        Money diff = totalAmount.subtract(paidAmount);
        return diff.isNegative() ? Money.zero(totalAmount.currency()) : diff;
    }

    public PaymentApplication applyPayment(Money payment, Instant now) {
        Objects.requireNonNull(payment, "payment must not be null");
        if (!payment.isPositive()) {
            throw new DomainValidationException("Payment amount must be strictly positive");
        }
        if (payment.currency() != totalAmount.currency()) {
            throw new DomainValidationException(
                    "Payment currency %s does not match invoice currency %s"
                            .formatted(payment.currency(), totalAmount.currency()));
        }
        if (!status.isPayable()) {
            throw new InvalidInvoiceStateException(
                    "Invoice %s in status %s cannot accept further payments".formatted(invoiceNumber, status));
        }

        Money remaining = remainingAmount();
        int cmp = payment.compareTo(remaining);
        Money appliedToReceivable;
        Money overpaymentPortion;
        InvoiceStatus nextStatus;
        ReconciliationOutcome outcome;

        if (cmp < 0) {
            appliedToReceivable = payment;
            overpaymentPortion = Money.zero(totalAmount.currency());
            nextStatus = InvoiceStatus.PARTIALLY_PAID;
            outcome = ReconciliationOutcome.PARTIAL_PAYMENT;
        } else if (cmp == 0) {
            appliedToReceivable = payment;
            overpaymentPortion = Money.zero(totalAmount.currency());
            nextStatus = InvoiceStatus.PAID;
            outcome = ReconciliationOutcome.MATCHED_EXACT;
        } else {
            appliedToReceivable = remaining;
            overpaymentPortion = payment.subtract(remaining);
            nextStatus = InvoiceStatus.OVERPAID;
            outcome = ReconciliationOutcome.OVERPAYMENT;
        }

        Invoice updatedInvoice = new Invoice(
                id,
                invoiceNumber,
                creditorIban,
                creditorAddress,
                debtorAddress,
                paymentReference,
                totalAmount,
                paidAmount.add(appliedToReceivable),
                overpaidAmount.add(overpaymentPortion),
                nextStatus,
                issueDate,
                dueDate,
                additionalInfo,
                createdAt,
                now,
                version
        );
        return new PaymentApplication(updatedInvoice, appliedToReceivable, overpaymentPortion, outcome);
    }

    public Invoice cancel(Instant now) {
        if (status != InvoiceStatus.OPEN) {
            throw new InvalidInvoiceStateException(
                    "Only OPEN invoices with zero payments can be cancelled; current status: " + status);
        }
        return new Invoice(
                id,
                invoiceNumber,
                creditorIban,
                creditorAddress,
                debtorAddress,
                paymentReference,
                totalAmount,
                paidAmount,
                overpaidAmount,
                InvoiceStatus.CANCELLED,
                issueDate,
                dueDate,
                additionalInfo,
                createdAt,
                now,
                version
        );
    }

    public UUID id() {
        return id;
    }

    public String invoiceNumber() {
        return invoiceNumber;
    }

    public SwissIban creditorIban() {
        return creditorIban;
    }

    public StructuredAddress creditorAddress() {
        return creditorAddress;
    }

    public StructuredAddress debtorAddress() {
        return debtorAddress;
    }

    public PaymentReference paymentReference() {
        return paymentReference;
    }

    public Money totalAmount() {
        return totalAmount;
    }

    public Money paidAmount() {
        return paidAmount;
    }

    public Money overpaidAmount() {
        return overpaidAmount;
    }

    public InvoiceStatus status() {
        return status;
    }

    public LocalDate issueDate() {
        return issueDate;
    }

    public LocalDate dueDate() {
        return dueDate;
    }

    public String additionalInfo() {
        return additionalInfo;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public long version() {
        return version;
    }

    public record PaymentApplication(
            Invoice updatedInvoice,
            Money appliedToReceivable,
            Money overpaymentPortion,
            ReconciliationOutcome outcome
    ) {
    }
}
