package ch.jinyanshao.reconciler.domain.service;

import ch.jinyanshao.reconciler.domain.model.AccountCode;
import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.JournalLine;
import ch.jinyanshao.reconciler.domain.model.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure domain factory producing balanced double-entry journal postings
 * following the Swiss KMU Chart of Accounts.
 */
public final class LedgerPostingFactory {

    private LedgerPostingFactory() {
    }

    public static JournalEntry forInvoiceIssued(Invoice invoice, Instant now) {
        Money total = invoice.totalAmount();
        return JournalEntry.create(
                JournalEntryType.INVOICE_ISSUED,
                invoice.id().toString(),
                "Invoice issued: " + invoice.invoiceNumber(),
                invoice.issueDate(),
                total.currency(),
                now,
                List.of(
                        JournalLine.debit(
                                AccountCode.ACCOUNTS_RECEIVABLE,
                                total,
                                "Receivable for invoice " + invoice.invoiceNumber()),
                        JournalLine.credit(
                                AccountCode.OPERATING_REVENUE,
                                total,
                                "Revenue recognized for invoice " + invoice.invoiceNumber())
                )
        );
    }

    public static JournalEntry forPaymentSettlement(
            BankTransaction tx,
            Invoice invoice,
            Money appliedAmount,
            Instant now
    ) {
        return JournalEntry.create(
                JournalEntryType.PAYMENT_SETTLEMENT,
                tx.id().toString(),
                "Payment settled for invoice " + invoice.invoiceNumber(),
                tx.bookingDate(),
                appliedAmount.currency(),
                now,
                List.of(
                        JournalLine.debit(
                                AccountCode.BANK,
                                appliedAmount,
                                "Bank credit ref " + safeRef(tx)),
                        JournalLine.credit(
                                AccountCode.ACCOUNTS_RECEIVABLE,
                                appliedAmount,
                                "Receivable settlement for invoice " + invoice.invoiceNumber())
                )
        );
    }

    public static JournalEntry forOverpayment(
            BankTransaction tx,
            Invoice invoice,
            Money appliedToReceivable,
            Money overpaymentPortion,
            Instant now
    ) {
        Money totalBankCredit = appliedToReceivable.add(overpaymentPortion);
        List<JournalLine> lines = new ArrayList<>(3);
        lines.add(JournalLine.debit(
                AccountCode.BANK,
                totalBankCredit,
                "Bank credit with overpayment ref " + safeRef(tx)));
        if (appliedToReceivable.isPositive()) {
            lines.add(JournalLine.credit(
                    AccountCode.ACCOUNTS_RECEIVABLE,
                    appliedToReceivable,
                    "Final receivable settlement for invoice " + invoice.invoiceNumber()));
        }
        lines.add(JournalLine.credit(
                AccountCode.CUSTOMER_OVERPAYMENTS,
                overpaymentPortion,
                "Customer overpayment liability on invoice " + invoice.invoiceNumber()));

        return JournalEntry.create(
                JournalEntryType.PAYMENT_OVERPAYMENT,
                tx.id().toString(),
                "Overpayment recorded for invoice " + invoice.invoiceNumber(),
                tx.bookingDate(),
                totalBankCredit.currency(),
                now,
                lines
        );
    }

    public static JournalEntry forSuspenseReceipt(BankTransaction tx, String reason, Instant now) {
        Money amount = tx.amount();
        return JournalEntry.create(
                JournalEntryType.SUSPENSE_RECEIPT,
                tx.id().toString(),
                "Unmatched receipt parked in suspense: " + reason,
                tx.bookingDate(),
                amount.currency(),
                now,
                List.of(
                        JournalLine.debit(
                                AccountCode.BANK,
                                amount,
                                "Unmatched bank credit ref " + safeRef(tx)),
                        JournalLine.credit(
                                AccountCode.SUSPENSE,
                                amount,
                                "Suspense liability pending manual allocation")
                )
        );
    }

    public static JournalEntry forManualAllocation(
            BankTransaction tx,
            Invoice invoice,
            Money appliedToReceivable,
            Money overpaymentPortion,
            LocalDate postingDate,
            Instant now
    ) {
        Money totalAllocated = appliedToReceivable.add(overpaymentPortion);
        List<JournalLine> lines = new ArrayList<>(3);
        lines.add(JournalLine.debit(
                AccountCode.SUSPENSE,
                totalAllocated,
                "Release suspense for manual allocation of tx " + tx.id()));
        if (appliedToReceivable.isPositive()) {
            lines.add(JournalLine.credit(
                    AccountCode.ACCOUNTS_RECEIVABLE,
                    appliedToReceivable,
                    "Manual receivable settlement for invoice " + invoice.invoiceNumber()));
        }
        if (overpaymentPortion.isPositive()) {
            lines.add(JournalLine.credit(
                    AccountCode.CUSTOMER_OVERPAYMENTS,
                    overpaymentPortion,
                    "Overpayment portion from manual allocation on invoice " + invoice.invoiceNumber()));
        }
        return JournalEntry.create(
                JournalEntryType.MANUAL_ALLOCATION,
                tx.id().toString(),
                "Manual suspense allocation to invoice " + invoice.invoiceNumber(),
                postingDate,
                totalAllocated.currency(),
                now,
                lines
        );
    }

    public static JournalEntry forBankDebitCharge(BankTransaction tx, Instant now) {
        Money amount = tx.amount();
        return JournalEntry.create(
                JournalEntryType.BANK_CHARGE,
                tx.id().toString(),
                "Bank debit/charge booking ref " + safeRef(tx),
                tx.bookingDate(),
                amount.currency(),
                now,
                List.of(
                        JournalLine.debit(
                                AccountCode.BANK_CHARGES,
                                amount,
                                "Bank debit charge " + safeRef(tx)),
                        JournalLine.credit(
                                AccountCode.BANK,
                                amount,
                                "Bank account outflow " + safeRef(tx))
                )
        );
    }

    private static String safeRef(BankTransaction tx) {
        if (tx.bankTxReference() != null && !tx.bankTxReference().isBlank()) {
            return tx.bankTxReference();
        }
        return tx.idempotencyKey();
    }
}
