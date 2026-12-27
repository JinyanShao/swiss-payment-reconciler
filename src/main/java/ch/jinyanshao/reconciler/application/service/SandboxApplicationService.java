package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.in.ImportReconciliationResult;
import ch.jinyanshao.reconciler.application.port.in.IssueInvoiceCommand;
import ch.jinyanshao.reconciler.application.port.out.SandboxResetPort;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.model.StructuredAddress;
import ch.jinyanshao.reconciler.domain.service.ReferenceChecksumValidator;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "reconciler.sandbox.enabled", havingValue = "true", matchIfMissing = false)
public class SandboxApplicationService {

    private static final String DEMO_QR_IBAN = "CH4431999123000889012";
    private static final String DEMO_STD_IBAN = "CH5800791123000889012";

    private static final StructuredAddress CREDITOR = new StructuredAddress(
            "Helvetia Precision SA",
            "Rue du Rhône",
            "42",
            "1204",
            "Genève",
            "CH"
    );

    private final SandboxResetPort sandboxResetPort;
    private final InvoiceApplicationService invoiceService;
    private final ReconciliationApplicationService reconciliationService;
    private final Clock clock;

    public SandboxApplicationService(
            SandboxResetPort sandboxResetPort,
            InvoiceApplicationService invoiceService,
            ReconciliationApplicationService reconciliationService,
            Clock clock
    ) {
        this.sandboxResetPort = sandboxResetPort;
        this.invoiceService = invoiceService;
        this.reconciliationService = reconciliationService;
        this.clock = clock;
    }

    public void resetEmpty() {
        sandboxResetPort.resetTransactionalData();
    }

    public SandboxSeedSummary seedDemoDataset() {
        sandboxResetPort.resetTransactionalData();
        LocalDate today = LocalDate.now(clock);
        LocalDate due = today.plusDays(30);

        String qrr101 = ReferenceChecksumValidator.generateQrReference("21000000000313947143000101");
        String qrr102 = ReferenceChecksumValidator.generateQrReference("21000000000313947143000102");
        String scor103 = ReferenceChecksumValidator.generateCreditorReference("INV2026103");
        String qrr104 = ReferenceChecksumValidator.generateQrReference("21000000000313947143000104");

        List<Invoice> invoices = List.of(
                invoiceService.issueInvoice(new IssueInvoiceCommand(
                        "INV-2026-101",
                        DEMO_QR_IBAN,
                        CREDITOR,
                        new StructuredAddress("Atelier Horloger du Jura SA", "Avenue Léopold-Robert", "18", "2300", "La Chaux-de-Fonds", "CH"),
                        ReferenceType.QRR,
                        qrr101,
                        Currency.CHF,
                        new BigDecimal("1250.00"),
                        today.minusDays(5),
                        due,
                        "Système de métrologie optique — Lot A"
                )),
                invoiceService.issueInvoice(new IssueInvoiceCommand(
                        "INV-2026-102",
                        DEMO_QR_IBAN,
                        CREDITOR,
                        new StructuredAddress("Clinique Lémanique Sàrl", "Avenue de la Gare", "29", "1003", "Lausanne", "CH"),
                        ReferenceType.QRR,
                        qrr102,
                        Currency.CHF,
                        new BigDecimal("3400.00"),
                        today.minusDays(3),
                        due,
                        "Maintenance annuelle capteurs cliniques"
                )),
                invoiceService.issueInvoice(new IssueInvoiceCommand(
                        "INV-2026-103",
                        DEMO_STD_IBAN,
                        CREDITOR,
                        new StructuredAddress("Studio Architecture Genève Sàrl", "Rue des Bains", "14", "1205", "Genève", "CH"),
                        ReferenceType.SCOR,
                        scor103,
                        Currency.CHF,
                        new BigDecimal("890.00"),
                        today.minusDays(2),
                        due,
                        "Audit acoustique & plans techniques"
                )),
                invoiceService.issueInvoice(new IssueInvoiceCommand(
                        "INV-2026-104",
                        DEMO_QR_IBAN,
                        CREDITOR,
                        new StructuredAddress("Boulangerie Romande SA", "Grand-Rue", "7", "1700", "Fribourg", "CH"),
                        ReferenceType.QRR,
                        qrr104,
                        Currency.CHF,
                        new BigDecimal("2100.00"),
                        today.minusDays(7),
                        due,
                        "Équipement de régulation thermique"
                ))
        );

        String initialCamt054 = buildInitialCamt054(today.toString(), qrr104);
        ImportReconciliationResult batchResult = reconciliationService.importAndReconcile(
                "seed-camt054-intraday.xml",
                initialCamt054.getBytes(StandardCharsets.UTF_8)
        );

        return new SandboxSeedSummary(invoices.size(), batchResult.batch().id(), batchResult.records().size());
    }

    private String buildInitialCamt054(String bookingDate, String qrr104) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn>
                        <GrpHdr>
                            <MsgId>MSG-SEED-CAMT054-001</MsgId>
                            <CreDtTm>%sT09:15:00+01:00</CreDtTm>
                        </GrpHdr>
                        <Ntfctn>
                            <Id>NTF-SEED-01</Id>
                            <Acct>
                                <Id><IBAN>%s</IBAN></Id>
                                <Ccy>CHF</Ccy>
                            </Acct>
                            <Ntry>
                                <NtryRef>SEED-BATCH-01</NtryRef>
                                <Amt Ccy="CHF">2090.00</Amt>
                                <CdtDbtInd>CRDT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>%s</Dt></BookgDt>
                                <ValDt><Dt>%s</Dt></ValDt>
                                <AcctSvcrRef>SEED-NTRY-001</AcctSvcrRef>
                                <NtryDtls>
                                    <TxDtls>
                                        <Refs>
                                            <AcctSvcrRef>CH-SEED-TX-001</AcctSvcrRef>
                                            <EndToEndId>E2E-SEED-PARTIAL-104</EndToEndId>
                                        </Refs>
                                        <Amt Ccy="CHF">1200.00</Amt>
                                        <CdtDbtInd>CRDT</CdtDbtInd>
                                        <RltdPties>
                                            <Dbtr><Pty><Nm>Boulangerie Romande SA</Nm></Pty></Dbtr>
                                        </RltdPties>
                                        <RmtInf>
                                            <Strd>
                                                <CdtrRefInf>
                                                    <Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp>
                                                    <Ref>%s</Ref>
                                                </CdtrRefInf>
                                            </Strd>
                                        </RmtInf>
                                    </TxDtls>
                                    <TxDtls>
                                        <Refs>
                                            <AcctSvcrRef>CH-SEED-TX-002</AcctSvcrRef>
                                            <EndToEndId>E2E-SEED-SUSPENSE-103</EndToEndId>
                                        </Refs>
                                        <Amt Ccy="CHF">890.00</Amt>
                                        <CdtDbtInd>CRDT</CdtDbtInd>
                                        <RltdPties>
                                            <Dbtr><Pty><Nm>Studio Architecture Geneve</Nm></Pty></Dbtr>
                                        </RltdPties>
                                        <RmtInf>
                                            <Ustrd>Reglement Studio Architecture sans reference</Ustrd>
                                        </RmtInf>
                                    </TxDtls>
                                </NtryDtls>
                            </Ntry>
                            <Ntry>
                                <NtryRef>SEED-FEE-01</NtryRef>
                                <Amt Ccy="CHF">12.50</Amt>
                                <CdtDbtInd>DBIT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>%s</Dt></BookgDt>
                                <ValDt><Dt>%s</Dt></ValDt>
                                <AcctSvcrRef>CH-SEED-FEE-003</AcctSvcrRef>
                                <BkTxCd>
                                    <Domn>
                                        <Cd>ACMT</Cd>
                                        <Fmly>
                                            <Cd>MDOP</Cd>
                                            <SubFmlyCd>CHRG</SubFmlyCd>
                                        </Fmly>
                                    </Domn>
                                </BkTxCd>
                                <NtryDtls>
                                    <TxDtls>
                                        <Refs>
                                            <AcctSvcrRef>CH-SEED-FEE-003</AcctSvcrRef>
                                            <EndToEndId>E2E-SEED-FEE-003</EndToEndId>
                                        </Refs>
                                        <Amt Ccy="CHF">12.50</Amt>
                                        <CdtDbtInd>DBIT</CdtDbtInd>
                                        <RmtInf>
                                            <Ustrd>Frais tenue de compte SIX</Ustrd>
                                        </RmtInf>
                                    </TxDtls>
                                </NtryDtls>
                            </Ntry>
                        </Ntfctn>
                    </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(bookingDate, DEMO_QR_IBAN, bookingDate, bookingDate, qrr104, bookingDate, bookingDate);
    }

    public record SandboxSeedSummary(int seededInvoices, UUID initialBatchId, int initialTransactions) {
    }
}
