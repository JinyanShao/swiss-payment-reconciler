package ch.jinyanshao.reconciler.domain.service;

import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.ReconciliationDecision;
import ch.jinyanshao.reconciler.domain.model.ReconciliationOutcome;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import java.time.Instant;
import java.util.Optional;

/**
 * Pure deterministic Swiss payment reconciliation engine.
 * Evaluates incoming ISO 20022 transactions against candidate invoices and emits
 * both state transitions and balanced double-entry ledger postings.
 */
public class ReconciliationEngine {

    public ReconciliationDecision reconcile(
            BankTransaction transaction,
            Optional<Invoice> candidateInvoice,
            Instant now
    ) {
        Currency currency = transaction.amount().currency();
        Money zero = Money.zero(currency);

        if (transaction.reversal()) {
            return new ReconciliationDecision(
                    ReconciliationOutcome.IGNORED_NON_CREDIT,
                    Optional.empty(),
                    Optional.empty(),
                    zero,
                    zero,
                    zero,
                    true,
                    "Bank reversal indicator set; ignored for automated receivable settlement and flagged for review"
            );
        }

        if (transaction.creditDebitIndicator() == CreditDebitIndicator.DBIT) {
            if (transaction.isExplicitBankCharge()) {
                JournalEntry bankChargeEntry = LedgerPostingFactory.forBankDebitCharge(transaction, now);
                return new ReconciliationDecision(
                        ReconciliationOutcome.IGNORED_NON_CREDIT,
                        Optional.empty(),
                        Optional.of(bankChargeEntry),
                        zero,
                        zero,
                        zero,
                        false,
                        "Explicit ISO 20022 bank charge (%s) posted to bank charges (6940); excluded from receivable matching"
                                .formatted(transaction.bankTxCode())
                );
            }
            String codeInfo = transaction.bankTxCode() != null ? transaction.bankTxCode() : "UNSPECIFIED";
            return new ReconciliationDecision(
                    ReconciliationOutcome.IGNORED_NON_CREDIT,
                    Optional.empty(),
                    Optional.empty(),
                    zero,
                    zero,
                    zero,
                    true,
                    "Outgoing debit (%s) is outside automated AR/bank-charge scope; no ledger entry posted and flagged for manual review"
                            .formatted(codeInfo)
            );
        }

        if (transaction.rawReference() == null || transaction.rawReference().isBlank()) {
            return parkInSuspense(
                    transaction,
                    ReconciliationOutcome.UNMATCHED_NO_REFERENCE,
                    "No QRR or SCOR structured payment reference supplied",
                    now
            );
        }

        if (!isReferenceChecksumValid(transaction.referenceType(), transaction.normalizedReference())) {
            return parkInSuspense(
                    transaction,
                    ReconciliationOutcome.UNMATCHED_INVALID_REFERENCE,
                    "Payment reference failed SIX QRR Mod-10 / ISO 11649 SCOR Mod-97 checksum",
                    now
            );
        }

        if (candidateInvoice.isEmpty()) {
            return parkInSuspense(
                    transaction,
                    ReconciliationOutcome.UNMATCHED_UNKNOWN_REFERENCE,
                    "No invoice found for reference " + transaction.normalizedReference(),
                    now
            );
        }

        Invoice invoice = candidateInvoice.get();
        if (invoice.totalAmount().currency() != transaction.amount().currency()) {
            return parkInSuspense(
                    transaction,
                    ReconciliationOutcome.UNMATCHED_CURRENCY_MISMATCH,
                    "Currency mismatch: invoice %s is %s, received %s"
                            .formatted(invoice.invoiceNumber(), invoice.totalAmount().currency(), currency),
                    now
            );
        }

        if (!invoice.status().isPayable()) {
            return parkInSuspense(
                    transaction,
                    ReconciliationOutcome.UNMATCHED_INVOICE_NOT_PAYABLE,
                    "Invoice %s is in non-payable status %s"
                            .formatted(invoice.invoiceNumber(), invoice.status()),
                    now
            );
        }

        Invoice.PaymentApplication application = invoice.applyPayment(transaction.amount(), now);
        JournalEntry entry = switch (application.outcome()) {
            case MATCHED_EXACT, PARTIAL_PAYMENT -> LedgerPostingFactory.forPaymentSettlement(
                    transaction,
                    application.updatedInvoice(),
                    application.appliedToReceivable(),
                    now
            );
            case OVERPAYMENT -> LedgerPostingFactory.forOverpayment(
                    transaction,
                    application.updatedInvoice(),
                    application.appliedToReceivable(),
                    application.overpaymentPortion(),
                    now
            );
            default -> throw new IllegalStateException("Unexpected payment outcome: " + application.outcome());
        };

        String note = switch (application.outcome()) {
            case MATCHED_EXACT -> "Exact settlement of invoice " + invoice.invoiceNumber();
            case PARTIAL_PAYMENT -> "Partial settlement applied to invoice " + invoice.invoiceNumber();
            case OVERPAYMENT -> "Overpayment settled invoice " + invoice.invoiceNumber()
                    + " with excess " + application.overpaymentPortion() + " parked in 2050";
            default -> "";
        };

        return new ReconciliationDecision(
                application.outcome(),
                Optional.of(application.updatedInvoice()),
                Optional.of(entry),
                application.appliedToReceivable(),
                application.overpaymentPortion(),
                zero,
                false,
                note
        );
    }

    private ReconciliationDecision parkInSuspense(
            BankTransaction transaction,
            ReconciliationOutcome outcome,
            String reason,
            Instant now
    ) {
        Currency currency = transaction.amount().currency();
        Money zero = Money.zero(currency);
        JournalEntry suspenseEntry = LedgerPostingFactory.forSuspenseReceipt(transaction, reason, now);
        return new ReconciliationDecision(
                outcome,
                Optional.empty(),
                Optional.of(suspenseEntry),
                zero,
                zero,
                transaction.amount(),
                true,
                reason
        );
    }

    private boolean isReferenceChecksumValid(ReferenceType type, String normalizedReference) {
        if (type == null || normalizedReference == null || normalizedReference.isBlank()) {
            return false;
        }
        return switch (type) {
            case QRR -> ReferenceChecksumValidator.isValidQrReference(normalizedReference);
            case SCOR -> ReferenceChecksumValidator.isValidCreditorReference(normalizedReference);
        };
    }
}
