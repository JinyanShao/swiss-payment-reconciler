package ch.jinyanshao.reconciler.domain;

import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.MatchingCandidate;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.PaymentReference;
import ch.jinyanshao.reconciler.domain.model.ReconciliationOutcome;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import ch.jinyanshao.reconciler.domain.service.InvoiceMatchingAdvisor;
import ch.jinyanshao.reconciler.domain.service.ReferenceChecksumValidator;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InvoiceMatchingAdvisorTest {

    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    private static final SwissIban QR_IBAN = SwissIban.of(SwissDomainPrimitivesTest.VALID_QR_IBAN);
    private static final StructuredAddress CREDITOR = new StructuredAddress(
            "Acme SA", "Rue Exemple", "18", "1000", "Ville Exemple", "CH");

    private final InvoiceMatchingAdvisor advisor = new InvoiceMatchingAdvisor();

    @Test
    @DisplayName("Ranks exact amount + debtor name + invoice hint at 100 and orders candidates by confidence")
    void ranksStrongestCandidateFirst() {
        Invoice exactMatch = issueInvoice("INV-2026-101", "Société Exemple SA", "1250.00", Currency.CHF,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000101"));
        Invoice partialAmountOnly = issueInvoice("INV-2026-102", "Other Client AG", "2500.00", Currency.CHF,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 20),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000102"));
        Invoice unrelated = issueInvoice("INV-2026-103", "Unrelated Corp", "100.00", Currency.CHF,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 15),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000103"));

        BankTransaction tx = creditTx("1250.00", Currency.CHF, "Societe Exemple SA",
                "Paiement facture INV-2026-101", LocalDate.of(2026, 12, 8));
        ReconciliationRecord record = suspenseRecord(tx);

        List<MatchingCandidate> candidates = advisor.suggestMatches(
                record, tx, List.of(unrelated, partialAmountOnly, exactMatch), 3);

        assertThat(candidates).hasSize(2);
        assertThat(candidates.get(0).invoiceNumber()).isEqualTo("INV-2026-101");
        assertThat(candidates.get(0).confidenceScore()).isEqualTo(100);
        assertThat(candidates.get(0).matchReasons())
                .contains("Exact remaining amount match", "Exact debtor name match",
                        "Invoice number mentioned in remittance text");

        assertThat(candidates.get(1).invoiceNumber()).isEqualTo("INV-2026-102");
        assertThat(candidates.get(1).confidenceScore()).isEqualTo(35);
    }

    @Test
    @DisplayName("Supports partial debtor name overlap and filters non-payable, different currency, or non-suspense items")
    void filtersIneligibleInvoicesAndNonSuspenseRecords() {
        Invoice eurInvoice = issueInvoice("INV-EUR-1", "Alpine Studio SA", "500.00", Currency.EUR,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000201"));
        Invoice paidInvoice = issueInvoice("INV-PAID-1", "Alpine Studio SA", "500.00", Currency.CHF,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000202"))
                .applyPayment(Money.of("500.00", Currency.CHF), NOW).updatedInvoice();
        Invoice openOverpayCandidate = issueInvoice("INV-CHF-2", "Alpine Studio GmbH", "480.00", Currency.CHF,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 25),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000203"));

        BankTransaction tx = creditTx("500.00", Currency.CHF, "Alpine Studio",
                "Payment without reference", LocalDate.of(2026, 12, 8));
        ReconciliationRecord record = suspenseRecord(tx);

        List<MatchingCandidate> candidates = advisor.suggestMatches(
                record, tx, List.of(eurInvoice, paidInvoice, openOverpayCandidate), 3);

        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).invoiceNumber()).isEqualTo("INV-CHF-2");
        assertThat(candidates.get(0).confidenceScore()).isEqualTo(45);
        assertThat(candidates.get(0).matchReasons())
                .contains("Close amount match (potential overpayment within 10%)", "Partial debtor name match");

        BankTransaction reversalTx = new BankTransaction(
                UUID.randomUUID(), UUID.randomUUID(), QR_IBAN, "rev-key",
                Iso20022MessageType.CAMT_054_001_08, "TX-REV", "E2E-REV",
                CreditDebitIndicator.CRDT, true,
                LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 8),
                Money.of("500.00", Currency.CHF), null,
                null, null, "Alpine Studio", null, null, NOW);
        ReconciliationRecord zeroSuspense = new ReconciliationRecord(
                UUID.randomUUID(), reversalTx.id(), null, null,
                ReconciliationOutcome.IGNORED_NON_CREDIT,
                Money.zero(Currency.CHF), Money.zero(Currency.CHF), Money.zero(Currency.CHF),
                true, false, null, NOW, null, 0L);

        assertThat(advisor.suggestMatches(zeroSuspense, reversalTx, List.of(openOverpayCandidate), 3)).isEmpty();
    }

    @Test
    @DisplayName("Respects maxSuggestions limit and sorts ties by dueDate then invoiceNumber")
    void respectsMaxSuggestionsAndTieBreakers() {
        Invoice laterDue = issueInvoice("INV-B", "Demo SA", "100.00", Currency.CHF,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 28),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000301"));
        Invoice earlierDue = issueInvoice("INV-A", "Demo SA", "100.00", Currency.CHF,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 15),
                ReferenceChecksumValidator.generateQrReference("21000000000000000000000302"));

        BankTransaction tx = creditTx("100.00", Currency.CHF, "Demo SA", null, LocalDate.of(2026, 12, 8));
        ReconciliationRecord record = suspenseRecord(tx);

        List<MatchingCandidate> limited = advisor.suggestMatches(record, tx, List.of(laterDue, earlierDue), 1);

        assertThat(limited).hasSize(1);
        assertThat(limited.get(0).invoiceNumber()).isEqualTo("INV-A");
    }

    private Invoice issueInvoice(
            String invoiceNumber,
            String debtorName,
            String amount,
            Currency currency,
            LocalDate issueDate,
            LocalDate dueDate,
            String qrrRef
    ) {
        return Invoice.issue(
                invoiceNumber,
                QR_IBAN,
                CREDITOR,
                new StructuredAddress(debtorName, "Bahnhofstrasse", "10", "8001", "Zürich", "CH"),
                PaymentReference.QrReference.of(qrrRef),
                Money.of(amount, currency),
                issueDate,
                dueDate,
                null,
                NOW
        );
    }

    private BankTransaction creditTx(
            String amount,
            Currency currency,
            String debtorName,
            String remittance,
            LocalDate bookingDate
    ) {
        return new BankTransaction(
                UUID.randomUUID(),
                UUID.randomUUID(),
                QR_IBAN,
                "idem-" + UUID.randomUUID(),
                Iso20022MessageType.CAMT_054_001_08,
                "TX-" + UUID.randomUUID(),
                "E2E-1",
                CreditDebitIndicator.CRDT,
                false,
                bookingDate,
                bookingDate,
                Money.of(amount, currency),
                null,
                null,
                null,
                debtorName,
                null,
                remittance,
                NOW
        );
    }

    private ReconciliationRecord suspenseRecord(BankTransaction tx) {
        Currency c = tx.amount().currency();
        return new ReconciliationRecord(
                UUID.randomUUID(),
                tx.id(),
                null,
                null,
                ReconciliationOutcome.UNMATCHED_NO_REFERENCE,
                Money.zero(c),
                Money.zero(c),
                tx.amount(),
                true,
                false,
                null,
                NOW,
                null,
                0L
        );
    }
}
