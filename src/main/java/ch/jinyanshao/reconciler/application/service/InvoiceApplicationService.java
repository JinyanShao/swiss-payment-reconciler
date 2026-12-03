package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.in.IssueInvoiceCommand;
import ch.jinyanshao.reconciler.application.port.out.InvoiceRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.LedgerRepositoryPort;
import ch.jinyanshao.reconciler.application.port.out.QrBillGeneratorPort;
import ch.jinyanshao.reconciler.domain.exception.DuplicateResourceException;
import ch.jinyanshao.reconciler.domain.exception.ResourceNotFoundException;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.InvoiceStatus;
import ch.jinyanshao.reconciler.domain.model.JournalEntry;
import ch.jinyanshao.reconciler.domain.model.JournalEntryType;
import ch.jinyanshao.reconciler.domain.model.Money;
import ch.jinyanshao.reconciler.domain.model.PaymentReference;
import ch.jinyanshao.reconciler.domain.model.QrBillFormat;
import ch.jinyanshao.reconciler.domain.model.QrBillLanguage;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import ch.jinyanshao.reconciler.domain.service.LedgerPostingFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvoiceApplicationService {

    private final InvoiceRepositoryPort invoiceRepository;
    private final LedgerRepositoryPort ledgerRepository;
    private final QrBillGeneratorPort qrBillGenerator;
    private final Clock clock;

    public InvoiceApplicationService(
            InvoiceRepositoryPort invoiceRepository,
            LedgerRepositoryPort ledgerRepository,
            QrBillGeneratorPort qrBillGenerator,
            Clock clock
    ) {
        this.invoiceRepository = invoiceRepository;
        this.ledgerRepository = ledgerRepository;
        this.qrBillGenerator = qrBillGenerator;
        this.clock = clock;
    }

    @Transactional
    public Invoice issueInvoice(IssueInvoiceCommand cmd) {
        SwissIban creditorIban = SwissIban.of(cmd.creditorIban());
        PaymentReference paymentRef = PaymentReference.parse(cmd.referenceType(), cmd.paymentReference());
        Money totalAmount = Money.of(cmd.totalAmount(), cmd.currency());
        Instant now = clock.instant();

        if (invoiceRepository.existsByInvoiceNumber(cmd.invoiceNumber().trim())) {
            throw new DuplicateResourceException(
                    "Invoice with number '%s' already exists".formatted(cmd.invoiceNumber().trim()));
        }
        if (invoiceRepository.existsByReference(paymentRef.type(), paymentRef.normalizedValue())) {
            throw new DuplicateResourceException(
                    "Invoice with %s reference '%s' already exists"
                            .formatted(paymentRef.type(), paymentRef.normalizedValue()));
        }

        Invoice invoice = Invoice.issue(
                cmd.invoiceNumber(),
                creditorIban,
                cmd.creditorAddress(),
                cmd.debtorAddress(),
                paymentRef,
                totalAmount,
                cmd.issueDate(),
                cmd.dueDate(),
                cmd.additionalInfo(),
                now
        );

        Invoice saved = invoiceRepository.save(invoice);
        JournalEntry issuanceEntry = LedgerPostingFactory.forInvoiceIssued(saved, now);
        ledgerRepository.save(issuanceEntry);
        return saved;
    }

    @Transactional(readOnly = true)
    public Invoice getInvoice(UUID id) {
        return invoiceRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Invoice not found: " + id));
    }

    @Transactional(readOnly = true)
    public List<Invoice> listInvoices(InvoiceStatus statusFilter) {
        return invoiceRepository.findAll(statusFilter);
    }

    @Transactional
    public Invoice cancelInvoice(UUID id, String reason) {
        Invoice invoice = getInvoice(id);
        Instant now = clock.instant();
        Invoice cancelled = invoice.cancel(now);
        Invoice saved = invoiceRepository.save(cancelled);

        JournalEntry originalEntry = ledgerRepository
                .findFirstByReferenceIdAndEntryType(saved.id().toString(), JournalEntryType.INVOICE_ISSUED)
                .orElseThrow(() -> new IllegalStateException(
                        "Missing original INVOICE_ISSUED ledger entry for invoice " + saved.id()));

        String reversalReason = (reason == null || reason.isBlank())
                ? "Invoice " + saved.invoiceNumber() + " cancelled"
                : reason.trim();
        JournalEntry reversal = originalEntry.createReversal(LocalDate.now(clock), reversalReason, now);
        ledgerRepository.save(reversal);
        return saved;
    }

    @Transactional(readOnly = true)
    public byte[] generateQrBill(UUID invoiceId, QrBillFormat format, QrBillLanguage language) {
        Invoice invoice = getInvoice(invoiceId);
        return qrBillGenerator.generate(invoice, format, language);
    }
}
