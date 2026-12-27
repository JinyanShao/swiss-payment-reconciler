package ch.jinyanshao.reconciler.domain;

import ch.jinyanshao.reconciler.domain.exception.DomainValidationException;
import ch.jinyanshao.reconciler.domain.model.AccountCode;
import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.EntrySide;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.InvoiceStatus;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.PaymentReference;
import ch.jinyanshao.reconciler.domain.model.ReconciliationDecision;
import ch.jinyanshao.reconciler.domain.model.ReconciliationOutcome;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import ch.jinyanshao.reconciler.domain.service.ReconciliationEngine;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReconciliationEngineTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private static final SwissIban QR_IBAN = SwissIban.of(SwissDomainPrimitivesTest.VALID_QR_IBAN);
    private static final SwissIban STD_IBAN = SwissIban.of(SwissDomainPrimitivesTest.VALID_STANDARD_IBAN);
    private static final StructuredAddress CREDITOR = new StructuredAddress(
            "Acme SA", "Rue Exemple", "18", "1000", "Ville Exemple", "CH");
    private static final StructuredAddress DEBTOR = new StructuredAddress(
            "Example GmbH", "Musterstrasse", "5", "8000", "Musterstadt", "CH");

    private final ReconciliationEngine engine = new ReconciliationEngine();

    @Test
    @DisplayName("Invoice rejects incompatible QR-IBAN / SCOR and standard IBAN / QRR combinations")
    void enforcesIbanReferenceCompatibility() {
        assertThatThrownBy(() -> Invoice.issue(
                "INV-BAD-1",
                QR_IBAN,
                CREDITOR,
                DEBTOR,
                PaymentReference.CreditorReference.of(SwissDomainPrimitivesTest.VALID_SCOR),
                Money.of("100.00", Currency.CHF),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 31),
                null,
                NOW
        )).isInstanceOf(DomainValidationException.class).hasMessageContaining("QRR");

        assertThatThrownBy(() -> Invoice.issue(
                "INV-BAD-2",
                STD_IBAN,
                CREDITOR,
                DEBTOR,
                PaymentReference.QrReference.of(SwissDomainPrimitivesTest.VALID_QRR),
                Money.of("100.00", Currency.CHF),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 31),
                null,
                NOW
        )).isInstanceOf(DomainValidationException.class).hasMessageContaining("QR-IBAN");
    }

    @Test
    @DisplayName("Exact payment settles invoice to PAID and emits Dr 1020 / Cr 1100")
    void exactMatchSettlement() {
        Invoice invoice = openQrInvoice("1000.00", Currency.CHF);
        BankTransaction tx = creditTx("1000.00", Currency.CHF, ReferenceType.QRR,
                invoice.paymentReference().normalizedValue());

        ReconciliationDecision decision = engine.reconcile(tx, Optional.of(invoice), NOW);

        assertThat(decision.outcome()).isEqualTo(ReconciliationOutcome.MATCHED_EXACT);
        assertThat(decision.requiresManualReview()).isFalse();
        assertThat(decision.updatedInvoice()).isPresent();
        assertThat(decision.updatedInvoice().get().status()).isEqualTo(InvoiceStatus.PAID);
        assertThat(decision.updatedInvoice().get().remainingAmount()).isEqualTo(Money.zero(Currency.CHF));
        assertThat(decision.journalEntry()).isPresent();
        assertThat(decision.journalEntry().get().lines()).hasSize(2);
    }

    @Test
    @DisplayName("Two partial payments accumulate cleanly until invoice transitions to PAID")
    void multiInstallmentPartialPayments() {
        Invoice invoice = openQrInvoice("1000.00", Currency.CHF);
        BankTransaction first = creditTx("400.00", Currency.CHF, ReferenceType.QRR,
                invoice.paymentReference().normalizedValue());

        ReconciliationDecision firstDecision = engine.reconcile(first, Optional.of(invoice), NOW);
        assertThat(firstDecision.outcome()).isEqualTo(ReconciliationOutcome.PARTIAL_PAYMENT);
        Invoice partialInvoice = firstDecision.updatedInvoice().orElseThrow();
        assertThat(partialInvoice.status()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
        assertThat(partialInvoice.remainingAmount()).isEqualTo(Money.of("600.00", Currency.CHF));

        BankTransaction second = creditTx("600.00", Currency.CHF, ReferenceType.QRR,
                invoice.paymentReference().normalizedValue());
        ReconciliationDecision secondDecision = engine.reconcile(second, Optional.of(partialInvoice), NOW);
        assertThat(secondDecision.outcome()).isEqualTo(ReconciliationOutcome.MATCHED_EXACT);
        assertThat(secondDecision.updatedInvoice().orElseThrow().status()).isEqualTo(InvoiceStatus.PAID);
    }

    @Test
    @DisplayName("Overpayment settles receivable and credits excess to 2050 Customer Overpayment Liability")
    void overpaymentBooksExcessToLiabilityAccount() {
        Invoice invoice = openQrInvoice("250.00", Currency.CHF);
        BankTransaction tx = creditTx("300.00", Currency.CHF, ReferenceType.QRR,
                invoice.paymentReference().normalizedValue());

        ReconciliationDecision decision = engine.reconcile(tx, Optional.of(invoice), NOW);

        assertThat(decision.outcome()).isEqualTo(ReconciliationOutcome.OVERPAYMENT);
        assertThat(decision.appliedAmount()).isEqualTo(Money.of("250.00", Currency.CHF));
        assertThat(decision.overpaymentAmount()).isEqualTo(Money.of("50.00", Currency.CHF));
        assertThat(decision.updatedInvoice().orElseThrow().status()).isEqualTo(InvoiceStatus.OVERPAID);

        var lines = decision.journalEntry().orElseThrow().lines();
        assertThat(lines).hasSize(3);
        assertThat(lines).anyMatch(l -> l.accountCode() == AccountCode.BANK
                && l.side() == EntrySide.DEBIT && l.amount().equals(Money.of("300.00", Currency.CHF)));
        assertThat(lines).anyMatch(l -> l.accountCode() == AccountCode.ACCOUNTS_RECEIVABLE
                && l.side() == EntrySide.CREDIT && l.amount().equals(Money.of("250.00", Currency.CHF)));
        assertThat(lines).anyMatch(l -> l.accountCode() == AccountCode.CUSTOMER_OVERPAYMENTS
                && l.side() == EntrySide.CREDIT && l.amount().equals(Money.of("50.00", Currency.CHF)));
    }

    @Test
    @DisplayName("Unmatched, invalid reference, currency mismatch, and cancelled invoice all route to 1090 Suspense")
    void unmatchedEdgeCasesRouteToSuspense() {
        Invoice chfInvoice = openQrInvoice("500.00", Currency.CHF);

        // 1. No reference
        ReconciliationDecision noRef = engine.reconcile(
                creditTx("100.00", Currency.CHF, null, null), Optional.empty(), NOW);
        assertThat(noRef.outcome()).isEqualTo(ReconciliationOutcome.UNMATCHED_NO_REFERENCE);
        assertThat(noRef.requiresManualReview()).isTrue();
        assertThat(noRef.suspenseAmount()).isEqualTo(Money.of("100.00", Currency.CHF));

        // 2. Invalid QRR checksum
        ReconciliationDecision badChecksum = engine.reconcile(
                creditTx("100.00", Currency.CHF, ReferenceType.QRR, "210000000003139471430009018"),
                Optional.empty(), NOW);
        assertThat(badChecksum.outcome()).isEqualTo(ReconciliationOutcome.UNMATCHED_INVALID_REFERENCE);
        assertThat(badChecksum.requiresManualReview()).isTrue();

        // 3. Unknown reference
        ReconciliationDecision unknown = engine.reconcile(
                creditTx("100.00", Currency.CHF, ReferenceType.QRR, chfInvoice.paymentReference().normalizedValue()),
                Optional.empty(), NOW);
        assertThat(unknown.outcome()).isEqualTo(ReconciliationOutcome.UNMATCHED_UNKNOWN_REFERENCE);

        // 4. Currency mismatch
        ReconciliationDecision mismatch = engine.reconcile(
                creditTx("500.00", Currency.EUR, ReferenceType.QRR, chfInvoice.paymentReference().normalizedValue()),
                Optional.of(chfInvoice), NOW);
        assertThat(mismatch.outcome()).isEqualTo(ReconciliationOutcome.UNMATCHED_CURRENCY_MISMATCH);
        assertThat(mismatch.requiresManualReview()).isTrue();

        // 5. Cancelled invoice
        Invoice cancelled = chfInvoice.cancel(NOW);
        ReconciliationDecision notPayable = engine.reconcile(
                creditTx("500.00", Currency.CHF, ReferenceType.QRR, cancelled.paymentReference().normalizedValue()),
                Optional.of(cancelled), NOW);
        assertThat(notPayable.outcome()).isEqualTo(ReconciliationOutcome.UNMATCHED_INVOICE_NOT_PAYABLE);
    }

    @Test
    @DisplayName("Only explicit ISO 20022 CHRG/FEES debits post to 6940; other debits and reversals route to manual review")
    void debitAndReversalNeverSettleInvoices() {
        Invoice invoice = openQrInvoice("200.00", Currency.CHF);

        // 1. Explicit ISO 20022 bank charge (ACMT/MDOP/CHRG) -> posts Dr 6940 / Cr 1020
        BankTransaction explicitFee = new BankTransaction(
                UUID.randomUUID(), UUID.randomUUID(), QR_IBAN, "KEY-DBIT-FEE", Iso20022MessageType.CAMT_053_001_08,
                "FEE-001", null, CreditDebitIndicator.DBIT, false,
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2),
                Money.of("15.00", Currency.CHF), null, null, null, null, null, "Monthly bank fee", NOW,
                "ACMT/MDOP/CHRG"
        );
        ReconciliationDecision feeDecision = engine.reconcile(explicitFee, Optional.of(invoice), NOW);
        assertThat(feeDecision.outcome()).isEqualTo(ReconciliationOutcome.IGNORED_NON_CREDIT);
        assertThat(feeDecision.requiresManualReview()).isFalse();
        assertThat(feeDecision.updatedInvoice()).isEmpty();
        assertThat(feeDecision.journalEntry()).isPresent();
        assertThat(feeDecision.journalEntry().get().lines())
                .anyMatch(l -> l.accountCode() == AccountCode.BANK_CHARGES && l.side() == EntrySide.DEBIT);

        // 2. Outgoing supplier payment (PMNT/ICDT/STDO) -> NOT classified as bank charge; manual review, no posting
        BankTransaction supplierWire = new BankTransaction(
                UUID.randomUUID(), UUID.randomUUID(), QR_IBAN, "KEY-DBIT-SUPP", Iso20022MessageType.CAMT_053_001_08,
                "WIRE-001", null, CreditDebitIndicator.DBIT, false,
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2),
                Money.of("4500.00", Currency.CHF), null, null, null, "Supplier AG", null, "Supplier invoice", NOW,
                "PMNT/ICDT/STDO"
        );
        ReconciliationDecision supplierDecision = engine.reconcile(supplierWire, Optional.of(invoice), NOW);
        assertThat(supplierDecision.outcome()).isEqualTo(ReconciliationOutcome.IGNORED_NON_CREDIT);
        assertThat(supplierDecision.requiresManualReview()).isTrue();
        assertThat(supplierDecision.updatedInvoice()).isEmpty();
        assertThat(supplierDecision.journalEntry()).isEmpty();

        // 3. Uncoded DBIT (missing BkTxCd, even with "fee" text) -> NOT silently booked as bank charge
        BankTransaction uncodedDebit = new BankTransaction(
                UUID.randomUUID(), UUID.randomUUID(), QR_IBAN, "KEY-DBIT-UNCODED", Iso20022MessageType.CAMT_053_001_08,
                "OUT-002", null, CreditDebitIndicator.DBIT, false,
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2),
                Money.of("800.00", Currency.CHF), null, null, null, "Advisor SA", null, "Consulting fee", NOW,
                null
        );
        ReconciliationDecision uncodedDecision = engine.reconcile(uncodedDebit, Optional.of(invoice), NOW);
        assertThat(uncodedDecision.outcome()).isEqualTo(ReconciliationOutcome.IGNORED_NON_CREDIT);
        assertThat(uncodedDecision.requiresManualReview()).isTrue();
        assertThat(uncodedDecision.updatedInvoice()).isEmpty();
        assertThat(uncodedDecision.journalEntry()).isEmpty();

        // 4. Bank reversal indicator -> manual review, no posting
        BankTransaction reversalTx = new BankTransaction(
                UUID.randomUUID(), UUID.randomUUID(), QR_IBAN, "KEY-RVSL", Iso20022MessageType.CAMT_054_001_08,
                "RVSL-001", null, CreditDebitIndicator.CRDT, true,
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 2),
                Money.of("200.00", Currency.CHF), ReferenceType.QRR,
                invoice.paymentReference().normalizedValue(), invoice.paymentReference().normalizedValue(),
                "Debtor", null, "Reversal", NOW
        );
        ReconciliationDecision reversalDecision = engine.reconcile(reversalTx, Optional.of(invoice), NOW);
        assertThat(reversalDecision.outcome()).isEqualTo(ReconciliationOutcome.IGNORED_NON_CREDIT);
        assertThat(reversalDecision.updatedInvoice()).isEmpty();
        assertThat(reversalDecision.journalEntry()).isEmpty();
        assertThat(reversalDecision.requiresManualReview()).isTrue();
    }

    private Invoice openQrInvoice(String amount, Currency currency) {
        return Invoice.issue(
                "INV-2026-1001",
                QR_IBAN,
                CREDITOR,
                DEBTOR,
                PaymentReference.QrReference.of(SwissDomainPrimitivesTest.VALID_QRR),
                Money.of(amount, currency),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 31),
                "Consulting services Q4",
                NOW
        );
    }

    private BankTransaction creditTx(String amount, Currency currency, ReferenceType refType, String ref) {
        return new BankTransaction(
                UUID.randomUUID(),
                UUID.randomUUID(),
                QR_IBAN,
                "IDEMP-" + UUID.randomUUID(),
                Iso20022MessageType.CAMT_054_001_08,
                "BANK-REF-1",
                "E2E-1",
                CreditDebitIndicator.CRDT,
                false,
                LocalDate.of(2026, 12, 2),
                LocalDate.of(2026, 12, 2),
                Money.of(amount, currency),
                refType,
                ref,
                ref,
                "Example GmbH",
                "CH5800791123000889012",
                null,
                NOW
        );
    }
}
