package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.out.BankTransactionRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.InvoiceRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.LedgerRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.ReconciliationRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.AccountCode;
import ch.jinyanshao.reconciler.domain.model.BankTransaction;
import ch.jinyanshao.reconciler.domain.model.CreditDebitIndicator;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.EntrySide;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.JournalLine;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.PaymentReference;
import ch.jinyanshao.reconciler.domain.model.ReconciliationOutcome;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import ch.jinyanshao.reconciler.domain.service.InvoiceMatchingAdvisor;
import ch.jinyanshao.reconciler.domain.service.ReferenceChecksumValidator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ManualResolutionAuditAndMetricsTest {

    private static final Instant NOW = Instant.parse("2026-12-09T14:00:00Z");
    private static final SwissIban QR_IBAN = SwissIban.of("CH4431999123000889012");

    private ReconciliationRepositoryPort reconciliationRepository;
    private BankTransactionRepositoryPort bankTransactionRepository;
    private InvoiceRepositoryPort invoiceRepository;
    private LedgerRepositoryPort ledgerRepository;
    private SimpleMeterRegistry meterRegistry;
    private ManualResolutionApplicationService service;

    @BeforeEach
    void setUp() {
        reconciliationRepository = mock(ReconciliationRepositoryPort.class);
        bankTransactionRepository = mock(BankTransactionRepositoryPort.class);
        invoiceRepository = mock(InvoiceRepositoryPort.class);
        ledgerRepository = mock(LedgerRepositoryPort.class);
        meterRegistry = new SimpleMeterRegistry();
        service = new ManualResolutionApplicationService(
                reconciliationRepository,
                bankTransactionRepository,
                invoiceRepository,
                ledgerRepository,
                new InvoiceMatchingAdvisor(),
                meterRegistry,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    @DisplayName("Records resolvedBy actor and increments Micrometer counters and pending gauge")
    void recordsAuditActorAndBusinessMetrics() {
        when(reconciliationRepository.countUnresolvedManualReviewQueue()).thenReturn(2L);
        assertThat(meterRegistry.get("reconciler.manual_review.pending").gauge().value()).isEqualTo(2.0);

        Invoice invoice = Invoice.issue(
                "INV-AUD-1",
                QR_IBAN,
                new StructuredAddress("Acme SA", "Rue Exemple", "1", "1000", "Lausanne", "CH"),
                new StructuredAddress("Client SA", "Bahnhofstrasse", "2", "8001", "Zürich", "CH"),
                PaymentReference.QrReference.of(
                        ReferenceChecksumValidator.generateQrReference("21000000000000000000000401")),
                Money.of("200.00", Currency.CHF),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 31),
                null,
                NOW
        );
        BankTransaction tx = new BankTransaction(
                UUID.randomUUID(), UUID.randomUUID(), QR_IBAN, "idem-1",
                Iso20022MessageType.CAMT_054_001_08, "TX-1", "E2E-1",
                CreditDebitIndicator.CRDT, false,
                LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 9),
                Money.of("200.00", Currency.CHF), null, null, null,
                "Client SA", null, "INV-AUD-1", NOW
        );
        ReconciliationRecord pending = new ReconciliationRecord(
                UUID.randomUUID(), tx.id(), null, null,
                ReconciliationOutcome.UNMATCHED_NO_REFERENCE,
                Money.zero(Currency.CHF), Money.zero(Currency.CHF), Money.of("200.00", Currency.CHF),
                true, false, null, NOW, null, 0L
        );

        when(reconciliationRepository.findById(pending.id())).thenReturn(Optional.of(pending));
        when(bankTransactionRepository.findById(tx.id())).thenReturn(Optional.of(tx));
        when(invoiceRepository.findById(invoice.id())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(ledgerRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(reconciliationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ReconciliationRecord allocated = service.allocateSuspenseToInvoice(
                pending.id(), invoice.id(), "Matched by phone", "alice.finance");

        assertThat(allocated.resolvedBy()).isEqualTo("alice.finance");
        assertThat(meterRegistry.get("reconciler.manual_review.resolved")
                .tag("action", "allocate").counter().count()).isEqualTo(1.0);

        ReconciliationRecord nonSuspense = new ReconciliationRecord(
                UUID.randomUUID(), tx.id(), null, null,
                ReconciliationOutcome.IGNORED_NON_CREDIT,
                Money.zero(Currency.CHF), Money.zero(Currency.CHF), Money.zero(Currency.CHF),
                true, false, null, NOW, null, 0L
        );
        when(reconciliationRepository.findById(nonSuspense.id())).thenReturn(Optional.of(nonSuspense));

        ReconciliationRecord acked = service.acknowledgeReviewItem(nonSuspense.id(), "Bank recall", "   ");
        assertThat(acked.resolvedBy()).isEqualTo("api-operator");
        assertThat(meterRegistry.get("reconciler.manual_review.resolved")
                .tag("action", "acknowledge").counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("Records createdBy actor on ledger reversal and increments reversal counter")
    void recordsCreatedByOnReversalAndIncrementsCounter() {
        JournalEntry original = JournalEntry.create(
                JournalEntryType.INVOICE_ISSUED,
                "INV-REV-1",
                "Issue invoice",
                LocalDate.of(2026, 12, 1),
                Currency.CHF,
                NOW,
                List.of(
                        new JournalLine(UUID.randomUUID(), AccountCode.ACCOUNTS_RECEIVABLE,
                                EntrySide.DEBIT, Money.of("100.00", Currency.CHF), "AR"),
                        new JournalLine(UUID.randomUUID(), AccountCode.OPERATING_REVENUE,
                                EntrySide.CREDIT, Money.of("100.00", Currency.CHF), "Rev")
                )
        );
        when(ledgerRepository.findById(original.id())).thenReturn(Optional.of(original));
        when(ledgerRepository.existsByReversalOfEntryId(original.id())).thenReturn(false);
        when(ledgerRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        JournalEntry reversal = service.reverseJournalEntry(original.id(), "Duplicate entry", "bob.controller");

        assertThat(reversal.createdBy()).isEqualTo("bob.controller");
        assertThat(meterRegistry.get("reconciler.ledger.reversals").counter().count()).isEqualTo(1.0);
    }
}
