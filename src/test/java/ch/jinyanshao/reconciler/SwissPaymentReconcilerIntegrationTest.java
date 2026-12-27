package ch.jinyanshao.reconciler;

import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.AddressDto;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.InvoiceResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.IssueInvoiceRequest;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.ManualAllocationRequest;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.TrialBalanceResponse;
import ch.jinyanshao.reconciler.application.port.out.InvoiceRepositoryPort;
import ch.jinyanshao.reconciler.domain.model.Currency;
import ch.jinyanshao.reconciler.domain.model.ReferenceType;
import ch.jinyanshao.reconciler.domain.service.ReferenceChecksumValidator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({TestcontainersConfiguration.class, SwissPaymentReconcilerIntegrationTest.ReadBarrierTestConfig.class})
@SpringBootTest
@AutoConfigureMockMvc
class SwissPaymentReconcilerIntegrationTest {

    static final class InvoiceReadBarrier {
        private volatile CyclicBarrier barrier;
        private final Set<Long> passedThreads = ConcurrentHashMap.newKeySet();

        void arm(int parties) {
            passedThreads.clear();
            barrier = new CyclicBarrier(parties);
        }

        void disarm() {
            barrier = null;
            passedThreads.clear();
        }

        void awaitOncePerThread() {
            CyclicBarrier active = barrier;
            if (active == null || !passedThreads.add(Thread.currentThread().threadId())) {
                return;
            }
            try {
                active.await(15, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException("Invoice read barrier failed", ex);
            }
        }
    }

    @TestConfiguration
    static class ReadBarrierTestConfig {
        @Bean
        InvoiceReadBarrier invoiceReadBarrier() {
            return new InvoiceReadBarrier();
        }

        @Bean
        static BeanPostProcessor invoiceReadBarrierPostProcessor(InvoiceReadBarrier barrier) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof InvoiceRepositoryPort target) {
                        return Proxy.newProxyInstance(
                                target.getClass().getClassLoader(),
                                new Class<?>[]{InvoiceRepositoryPort.class},
                                (proxy, method, args) -> {
                                    try {
                                        Object result = method.invoke(target, args);
                                        if ("findByReference".equals(method.getName())) {
                                            barrier.awaitOncePerThread();
                                        }
                                        return result;
                                    } catch (InvocationTargetException ite) {
                                        throw ite.getCause();
                                    }
                                });
                    }
                    return bean;
                }
            };
        }
    }

    private static final String QR_IBAN = "CH4431999123000889012";
    private static final String STD_IBAN = "CH5800791123000889012";

    private static final AddressDto CREDITOR = new AddressDto(
            "Acme SA", "Rue Exemple", "10", "1000", "Ville Exemple", "CH");
    private static final AddressDto DEBTOR = new AddressDto(
            "Example GmbH", "Musterstrasse", "22", "8000", "Musterstadt", "CH");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private InvoiceReadBarrier invoiceReadBarrier;

    @BeforeEach
    void resetTransactionalTables() {
        invoiceReadBarrier.disarm();
        // Ledger triggers prevent DELETE/UPDATE; TRUNCATE resets test fixtures cleanly between cases
        jdbcTemplate.execute(
                "TRUNCATE TABLE reconciliation_records, journal_lines, journal_entries, "
                        + "bank_transactions, import_batches, invoices RESTART IDENTITY CASCADE");
    }

    @Test
    @DisplayName("Full lifecycle: issue QR-Bill invoice, render PDF/SVG, reconcile exact/partial/overpayment, verify KMU trial balance")
    void endToEndReconciliationAndDoubleEntryLedger() throws Exception {
        String qrrExact = ReferenceChecksumValidator.generateQrReference("21000000000000000000000001");
        String qrrPartial = ReferenceChecksumValidator.generateQrReference("21000000000000000000000002");
        String scorOverpay = ReferenceChecksumValidator.generateCreditorReference("INV20260003");

        InvoiceResponse invExact = issueInvoice("INV-E2E-1", QR_IBAN, ReferenceType.QRR, qrrExact, "1000.00", Currency.CHF);
        InvoiceResponse invPartial = issueInvoice("INV-E2E-2", QR_IBAN, ReferenceType.QRR, qrrPartial, "500.00", Currency.CHF);
        InvoiceResponse invOverpay = issueInvoice("INV-E2E-3", STD_IBAN, ReferenceType.SCOR, scorOverpay, "200.00", Currency.CHF);

        // Render official SIX QR-Bill PDF & SVG
        MvcResult pdfRes = mockMvc.perform(get("/api/v1/invoices/{id}/qrbill", invExact.id())
                        .param("format", "PDF")
                        .param("language", "FR"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andReturn();
        byte[] pdfBytes = pdfRes.getResponse().getContentAsByteArray();
        assertThat(pdfBytes.length).isGreaterThan(5_000);
        assertThat(new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");

        MvcResult svgRes = mockMvc.perform(get("/api/v1/invoices/{id}/qrbill", invOverpay.id())
                        .param("format", "SVG")
                        .param("language", "EN"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/svg+xml"))
                .andReturn();
        assertThat(svgRes.getResponse().getContentAsString()).contains("<svg");

        // Import camt.054 with: exact match (1000), partial #1 (200), overpayment (250 on 200)
        String camt054Xml = buildCamt054(
                "MSG-54-001",
                QR_IBAN,
                List.of(
                        txBlock("TX-EXACT-1", "1000.00", "CHF", "CRDT", "QRR", qrrExact),
                        txBlock("TX-PART-1", "200.00", "CHF", "CRDT", "QRR", qrrPartial),
                        txBlock("TX-OVER-1", "250.00", "CHF", "CRDT", "SCOR", scorOverpay)
                )
        );
        MockMultipartFile file = new MockMultipartFile(
                "file", "camt054-day1.xml", MediaType.APPLICATION_XML_VALUE,
                camt054Xml.getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/v1/reconciliation/import").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotentReplay").value(false))
                .andExpect(jsonPath("$.batch.processedEntries").value(3))
                .andExpect(jsonPath("$.batch.duplicateEntries").value(0));

        // 1. File-level idempotency: re-uploading exact same file triggers idempotentReplay with zero duplicate postings
        int ledgerCountBeforeReplay = countJournalEntries();
        mockMvc.perform(multipart("/api/v1/reconciliation/import").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotentReplay").value(true));
        assertThat(countJournalEntries()).isEqualTo(ledgerCountBeforeReplay);

        // 2. Cross-message idempotency: camt.053 EOD repeats TX-EXACT-1 AND brings partial #2 (300) + bank fee DBIT (15)
        String camt053Xml = buildCamt053(
                "MSG-53-EOD",
                QR_IBAN,
                List.of(
                        txBlock("TX-EXACT-1", "1000.00", "CHF", "CRDT", "QRR", qrrExact),
                        txBlock("TX-PART-2", "300.00", "CHF", "CRDT", "QRR", qrrPartial)
                ),
                "TX-FEE-1", "15.00", "CHF"
        );
        mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .param("fileName", "camt053-eod.xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(camt053Xml))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotentReplay").value(false))
                .andExpect(jsonPath("$.batch.totalEntries").value(3))
                .andExpect(jsonPath("$.batch.processedEntries").value(2))
                .andExpect(jsonPath("$.batch.duplicateEntries").value(1));

        // Verify all invoice statuses after reconciliation
        mockMvc.perform(get("/api/v1/invoices/{id}", invExact.id()))
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.remainingAmount").value(0));
        mockMvc.perform(get("/api/v1/invoices/{id}", invPartial.id()))
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.paidAmount").value(500.00));
        mockMvc.perform(get("/api/v1/invoices/{id}", invOverpay.id()))
                .andExpect(jsonPath("$.status").value("OVERPAID"))
                .andExpect(jsonPath("$.paidAmount").value(200.00))
                .andExpect(jsonPath("$.overpaidAmount").value(50.00));

        // Verify Swiss KMU Trial Balance:
        // Issued AR/Rev = 1000 + 500 + 200 = 1700
        // Bank inflows = 1000 + 200 + 250 + 300 = 1750; Bank fee outflow = 15 -> Bank net = 1735.00
        // AR net = 0.00; Overpayments 2050 = 50.00; Revenue 3000 = 1700.00; Bank Charges 6940 = 15.00
        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertThat(tb.totalDebit()).isEqualByComparingTo(tb.totalCredit());
        assertAccountNet(tb, "1020", "1735.00");
        assertAccountNet(tb, "1100", "0.00");
        assertAccountNet(tb, "2050", "50.00");
        assertAccountNet(tb, "3000", "1700.00");
        assertAccountNet(tb, "6940", "15.00");
    }

    @Test
    @DisplayName("Unmatched suspense receipts enter manual review queue and clear 1090 Suspense upon allocation")
    void suspenseQueueManualAllocationAndInvoiceCancellationReversal() throws Exception {
        String qrrOpen = ReferenceChecksumValidator.generateQrReference("21000000000000000000000010");
        String qrrCancel = ReferenceChecksumValidator.generateQrReference("21000000000000000000000011");

        InvoiceResponse openInv = issueInvoice("INV-MAN-1", QR_IBAN, ReferenceType.QRR, qrrOpen, "300.00", Currency.CHF);
        InvoiceResponse cancelInv = issueInvoice("INV-CAN-1", QR_IBAN, ReferenceType.QRR, qrrCancel, "150.00", Currency.CHF);

        // Cancel OPEN invoice -> posts append-only reversal entry
        mockMvc.perform(post("/api/v1/invoices/{id}/cancel", cancelInv.id())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Customer cancelled order\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // Receive an unmatched credit (no reference) of CHF 300.00
        String unmatchedXml = buildCamt054NoRef("MSG-54-NOREF", QR_IBAN, "TX-NOREF-1", "300.00", "CHF");
        MvcResult importResult = mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(unmatchedXml))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].outcome").value("UNMATCHED_NO_REFERENCE"))
                .andExpect(jsonPath("$.records[0].requiresManualReview").value(true))
                .andReturn();

        String recordId = objectMapper.readTree(importResult.getResponse().getContentAsString())
                .path("records").get(0).path("id").asString();

        // Confirm parked in 1090 Suspense and visible in manual review queue with smart match suggestion
        assertAccountNet(fetchTrialBalance(Currency.CHF), "1090", "300.00");
        mockMvc.perform(get("/api/v1/reconciliation/manual-review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].suggestions.length()").value(1))
                .andExpect(jsonPath("$[0].suggestions[0].invoiceId").value(openInv.id().toString()))
                .andExpect(jsonPath("$[0].suggestions[0].invoiceNumber").value(openInv.invoiceNumber()))
                .andExpect(jsonPath("$[0].suggestions[0].confidenceScore").value(org.hamcrest.Matchers.greaterThanOrEqualTo(50)));

        // Manually allocate suspense receipt to openInv with explicit X-Actor audit header
        ManualAllocationRequest allocReq = new ManualAllocationRequest(openInv.id(), "Confirmed via email");
        mockMvc.perform(post("/api/v1/reconciliation/manual-review/{id}/allocate", recordId)
                        .header("X-Actor", "alice.finance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(allocReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("MANUALLY_RESOLVED"))
                .andExpect(jsonPath("$.resolved").value(true))
                .andExpect(jsonPath("$.resolvedBy").value("alice.finance"));

        // Queue empty, 1090 Suspense cleared to 0.00, AR cleared to 0.00, Bank = 300.00, Rev = 300.00
        mockMvc.perform(get("/api/v1/reconciliation/manual-review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertAccountNet(tb, "1090", "0.00");
        assertAccountNet(tb, "1100", "0.00");
        assertAccountNet(tb, "1020", "300.00");
        assertAccountNet(tb, "3000", "300.00");
    }

    @Test
    @DisplayName("Database-level append-only trigger blocks UPDATE and DELETE on double-entry ledger tables")
    void ledgerTablesRejectDirectSqlMutation() throws Exception {
        String qrr = ReferenceChecksumValidator.generateQrReference("21000000000000000000000020");
        issueInvoice("INV-IMMUT-1", QR_IBAN, ReferenceType.QRR, qrr, "100.00", Currency.CHF);

        UUID entryId = jdbcTemplate.queryForObject("SELECT id FROM journal_entries LIMIT 1", UUID.class);
        assertThat(entryId).isNotNull();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE journal_entries SET description = 'tampered' WHERE id = ?", entryId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM journal_lines WHERE journal_entry_id = ?", entryId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    @DisplayName("RFC 9457 ProblemDetail returned on invalid checksum, incompatible IBAN/ref, XXE, and deprecated .04 XML")
    void rfc9457ValidationAndSecurityRejections() throws Exception {
        // Tampered QRR check digit -> 400 ProblemDetail
        IssueInvoiceRequest badQrr = new IssueInvoiceRequest(
                "INV-BAD-QRR", QR_IBAN, CREDITOR, DEBTOR,
                ReferenceType.QRR, "210000000003139471430009018", Currency.CHF,
                new BigDecimal("100.00"), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), null);

        mockMvc.perform(post("/api/v1/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(badQrr)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Domain Validation Failed"));

        // XXE upload -> 422 ProblemDetail
        String xxe = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08"><BkToCstmrDbtCdtNtfctn/></Document>
                """;
        mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(xxe))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.title").value("ISO 20022 Message Rejected"));
    }

    @Test
    @DisplayName("Concurrent partial payments against same invoice succeed with zero lost updates via JPA @Version retry")
    void concurrentPartialPaymentsPreserveZeroLostUpdates() throws Exception {
        String qrr = ReferenceChecksumValidator.generateQrReference("21000000000000000000000099");
        InvoiceResponse invoice = issueInvoice("INV-CONC-1", QR_IBAN, ReferenceType.QRR, qrr, "1000.00", Currency.CHF);

        String xml1 = buildCamt054("MSG-CONC-1", QR_IBAN,
                List.of(txBlock("TX-CONC-1", "400.00", "CHF", "CRDT", "QRR", qrr)));
        String xml2 = buildCamt054("MSG-CONC-2", QR_IBAN,
                List.of(txBlock("TX-CONC-2", "600.00", "CHF", "CRDT", "QRR", qrr)));

        double conflictsBefore = counterCount("reconciler.optimistic_lock.conflicts");
        double retriesBefore = counterCount("reconciler.optimistic_lock.retries");
        double exhaustedBefore = counterCount("reconciler.optimistic_lock.exhausted");

        // Force both threads to hold the same initial invoice @Version snapshot before either saves
        invoiceReadBarrier.arm(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (String payload : List.of(xml1, xml2)) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    MvcResult res = mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                                    .contentType(MediaType.APPLICATION_XML)
                                    .content(payload))
                            .andReturn();
                    return res.getResponse().getStatus();
                }));
            }
            ready.await();
            start.countDown();

            for (Future<Integer> future : futures) {
                assertThat(future.get()).isEqualTo(200);
            }
        } finally {
            invoiceReadBarrier.disarm();
        }

        // Explicitly prove an optimistic lock conflict occurred and was recovered via retry
        double conflictsDelta = counterCount("reconciler.optimistic_lock.conflicts") - conflictsBefore;
        double retriesDelta = counterCount("reconciler.optimistic_lock.retries") - retriesBefore;
        double exhaustedDelta = counterCount("reconciler.optimistic_lock.exhausted") - exhaustedBefore;
        assertThat(conflictsDelta).isGreaterThanOrEqualTo(1.0);
        assertThat(retriesDelta).isGreaterThanOrEqualTo(1.0);
        assertThat(exhaustedDelta).isZero();
        assertThat(conflictsDelta).isEqualTo(retriesDelta + exhaustedDelta);

        // Verify zero lost updates: invoice must be PAID with paidAmount == 1000.00 and version >= 2
        MvcResult invRes = mockMvc.perform(get("/api/v1/invoices/{id}", invoice.id()))
                .andExpect(status().isOk())
                .andReturn();
        InvoiceResponse settled = objectMapper.readValue(
                invRes.getResponse().getContentAsString(), InvoiceResponse.class);

        assertThat(settled.status()).isEqualTo("PAID");
        assertThat(settled.paidAmount()).isEqualByComparingTo("1000.00");
        assertThat(settled.remainingAmount()).isEqualByComparingTo("0.00");
        assertThat(settled.version()).isGreaterThanOrEqualTo(2L);

        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertAccountNet(tb, "1020", "1000.00");
        assertAccountNet(tb, "1100", "0.00");
    }

    @Test
    @DisplayName("Intra-batch duplicate transactions and concurrent FAILED batch retries preserve exact batch counters")
    void intraBatchDuplicatesAndConcurrentFailedBatchResume() throws Exception {
        // 1. Fresh import with [TX-INTRA-1, TX-INTRA-1, TX-INTRA-2] -> total=3, processed=2, duplicate=1
        String qrr1 = ReferenceChecksumValidator.generateQrReference("21000000000000000000000051");
        String qrr2 = ReferenceChecksumValidator.generateQrReference("21000000000000000000000052");
        issueInvoice("INV-INTRA-1", QR_IBAN, ReferenceType.QRR, qrr1, "100.00", Currency.CHF);
        issueInvoice("INV-INTRA-2", QR_IBAN, ReferenceType.QRR, qrr2, "150.00", Currency.CHF);

        String intraXml = buildCamt054("MSG-INTRA-1", QR_IBAN, List.of(
                txBlock("TX-INTRA-1", "100.00", "CHF", "CRDT", "QRR", qrr1),
                txBlock("TX-INTRA-1", "100.00", "CHF", "CRDT", "QRR", qrr1),
                txBlock("TX-INTRA-2", "150.00", "CHF", "CRDT", "QRR", qrr2)
        ));
        mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(intraXml))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batch.totalEntries").value(3))
                .andExpect(jsonPath("$.batch.processedEntries").value(2))
                .andExpect(jsonPath("$.batch.duplicateEntries").value(1));

        Integer txCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM bank_transactions", Integer.class);
        assertThat(txCount).isEqualTo(2);

        // 2. Concurrent FAILED batch retry: atomic CAS allows exactly one winner and never clobbers counters
        String qrrFb = ReferenceChecksumValidator.generateQrReference("21000000000000000000000053");
        issueInvoice("INV-FB-IT", QR_IBAN, ReferenceType.QRR, qrrFb, "200.00", Currency.CHF);
        String fbXml = buildCamt054("MSG-FB-IT", QR_IBAN,
                List.of(txBlock("TX-FB-IT", "200.00", "CHF", "CRDT", "QRR", qrrFb)));
        String fbSha = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(fbXml.getBytes(StandardCharsets.UTF_8)));
        UUID fbBatchId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO import_batches (id, file_name, file_sha256, status, message_type, message_id, "
                        + "account_iban, creation_timestamp, total_entries, processed_entries, duplicate_entries, imported_at) "
                        + "VALUES (?, 'failed.xml', ?, 'FAILED', 'CAMT_054_001_08', 'MSG-FB-IT', ?, now(), 1, 0, 0, now())",
                fbBatchId, fbSha, QR_IBAN);

        CountDownLatch ready = new CountDownLatch(5);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(5)) {
            for (int i = 0; i < 5; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                                    .contentType(MediaType.APPLICATION_XML)
                                    .content(fbXml))
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }
            ready.await();
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : futures) {
                statuses.add(f.get());
            }
            assertThat(statuses.stream().filter(s -> s == 200).count()).isGreaterThanOrEqualTo(1);
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM import_batches WHERE id = ?", String.class, fbBatchId))
                .isEqualTo("COMPLETED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT processed_entries FROM import_batches WHERE id = ?", Integer.class, fbBatchId))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT duplicate_entries FROM import_batches WHERE id = ?", Integer.class, fbBatchId))
                .isEqualTo(0);

        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertAccountNet(tb, "1020", "450.00");
        assertAccountNet(tb, "1100", "0.00");
    }

    @Test
    @DisplayName("Concurrent manual allocation of one suspense receipt allows exactly one winner (zero double-spend)")
    void concurrentManualAllocationPreventsDoubleSpend() throws Exception {
        String qrr1 = ReferenceChecksumValidator.generateQrReference("21000000000000000000000071");
        String qrr2 = ReferenceChecksumValidator.generateQrReference("21000000000000000000000072");
        InvoiceResponse inv1 = issueInvoice("INV-DBL-1", QR_IBAN, ReferenceType.QRR, qrr1, "250.00", Currency.CHF);
        InvoiceResponse inv2 = issueInvoice("INV-DBL-2", QR_IBAN, ReferenceType.QRR, qrr2, "250.00", Currency.CHF);

        String unmatchedXml = buildCamt054NoRef("MSG-54-DBL", QR_IBAN, "TX-DBL-1", "250.00", "CHF");
        MvcResult importRes = mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(unmatchedXml))
                .andExpect(status().isOk())
                .andReturn();
        String recordId = objectMapper.readTree(importRes.getResponse().getContentAsString())
                .path("records").get(0).path("id").asString();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (UUID targetInvoiceId : List.of(inv1.id(), inv2.id())) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    ManualAllocationRequest req = new ManualAllocationRequest(targetInvoiceId, "Concurrent alloc");
                    return mockMvc.perform(post("/api/v1/reconciliation/manual-review/{id}/allocate", recordId)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(objectMapper.writeValueAsString(req)))
                            .andReturn();
                }));
            }
            ready.await();
            start.countDown();

            List<Integer> statuses = new ArrayList<>();
            for (Future<MvcResult> f : futures) {
                MvcResult res = f.get();
                statuses.add(res.getResponse().getStatus());
                // Ensure sanitized RFC 9457 error never leaks internal JPA entity class names
                assertThat(res.getResponse().getContentAsString()).doesNotContain("JpaEntity");
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        }

        // 1090 Suspense must be exactly 0.00 (never negative -250.00) and total AR remaining = 250.00
        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertAccountNet(tb, "1090", "0.00");
        assertAccountNet(tb, "1100", "250.00");
    }

    @Test
    @DisplayName("Direct GL reversal is restricted to standalone BANK_CHARGE; sub-ledger entries stay consistent")
    void preventsDoubleReversalAndSupportsReversalReviewAcknowledgement() throws Exception {
        String qrrPaid = ReferenceChecksumValidator.generateQrReference("21000000000000000000000081");
        InvoiceResponse inv = issueInvoice("INV-REV-1", QR_IBAN, ReferenceType.QRR, qrrPaid, "400.00", Currency.CHF);

        UUID invoiceIssuedEntryId = jdbcTemplate.queryForObject(
                "SELECT id FROM journal_entries WHERE entry_type = 'INVOICE_ISSUED' LIMIT 1", UUID.class);

        // 1. Direct GL reversal of INVOICE_ISSUED must be rejected (use /invoices/{id}/cancel instead)
        mockMvc.perform(post("/api/v1/ledger/entries/{id}/reverse", invoiceIssuedEntryId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Audit correction\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("/cancel")));

        // 2. Import payment settlement + explicit bank charge via camt.053
        String camt053 = buildCamt053(
                "MSG-REV-53",
                QR_IBAN,
                List.of(txBlock("TX-REV-PAY", "400.00", "CHF", "CRDT", "QRR", qrrPaid)),
                "TX-REV-FEE", "18.00", "CHF"
        );
        mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(camt053))
                .andExpect(status().isOk());

        UUID paymentEntryId = jdbcTemplate.queryForObject(
                "SELECT id FROM journal_entries WHERE entry_type = 'PAYMENT_SETTLEMENT' LIMIT 1", UUID.class);
        UUID bankChargeEntryId = jdbcTemplate.queryForObject(
                "SELECT id FROM journal_entries WHERE entry_type = 'BANK_CHARGE' LIMIT 1", UUID.class);
        int entriesBefore = countJournalEntries();

        // Direct GL reversal of PAYMENT_SETTLEMENT must be rejected to keep invoice PAID state & AR 1100 in sync
        mockMvc.perform(post("/api/v1/ledger/entries/{id}/reverse", paymentEntryId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Should not desync invoice\"}"))
                .andExpect(status().isBadRequest());
        assertThat(countJournalEntries()).isEqualTo(entriesBefore);
        mockMvc.perform(get("/api/v1/invoices/{id}", inv.id()))
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.paidAmount").value(400.00));

        // 3. Direct GL reversal of standalone BANK_CHARGE succeeds once and blocks duplicate reversal (409)
        mockMvc.perform(post("/api/v1/ledger/entries/{id}/reverse", bankChargeEntryId)
                        .header("X-Actor", "claire.audit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Bank refunded clearing fee\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entryType").value("REVERSAL"))
                .andExpect(jsonPath("$.createdBy").value("claire.audit"));

        mockMvc.perform(post("/api/v1/ledger/entries/{id}/reverse", bankChargeEntryId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Duplicate retry\"}"))
                .andExpect(status().isConflict());

        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertAccountNet(tb, "6940", "0.00");
        assertAccountNet(tb, "1020", "400.00");
        assertAccountNet(tb, "1100", "0.00");

        // 4. Bank reversal notification (RvslInd=true) enters manual review and closes via /acknowledge
        String rvslXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>MSG-RVSL-1</MsgId><CreDtTm>2026-12-02T16:00:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>NTF-RVSL</Id>
                      <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">400.00</Amt>
                        <CdtDbtInd>CRDT</CdtDbtInd>
                        <RvslInd>true</RvslInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                        <ValDt><Dt>2026-12-02</Dt></ValDt>
                        <AcctSvcrRef>TX-RVSL-001</AcctSvcrRef>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(QR_IBAN);

        MvcResult importRes = mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(rvslXml))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].outcome").value("IGNORED_NON_CREDIT"))
                .andExpect(jsonPath("$.records[0].requiresManualReview").value(true))
                .andReturn();
        String rvslRecordId = objectMapper.readTree(importRes.getResponse().getContentAsString())
                .path("records").get(0).path("id").asString();

        mockMvc.perform(post("/api/v1/reconciliation/manual-review/{id}/acknowledge", rvslRecordId)
                        .header("X-Actor", "bob.controller")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolutionNote\":\"Verified bank recall\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolved").value(true))
                .andExpect(jsonPath("$.requiresManualReview").value(false))
                .andExpect(jsonPath("$.resolvedBy").value("bob.controller"));
    }

    @Test
    @DisplayName("Rejected malformed batch XML leaves invoices, batches, transactions, and ledger completely unchanged")
    void rejectsMalformedBatchWithoutMutatingInvoicesOrLedger() throws Exception {
        String qrr = ReferenceChecksumValidator.generateQrReference("21000000000000000000000088");
        InvoiceResponse inv = issueInvoice("INV-MAL-1", QR_IBAN, ReferenceType.QRR, qrr, "1000.00", Currency.CHF);

        String missingTxAmtXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>MSG-MAL-MISSING</MsgId><CreDtTm>2026-12-02T14:00:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>NTF-MAL-1</Id>
                      <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">1000.00</Amt>
                        <CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                        <ValDt><Dt>2026-12-02</Dt></ValDt>
                        <NtryDtls>
                          <TxDtls>
                            <Refs><AcctSvcrRef>TX-MAL-1</AcctSvcrRef></Refs>
                            <Amt Ccy="CHF">600.00</Amt>
                            <RmtInf><Strd><CdtrRefInf><Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp><Ref>%s</Ref></CdtrRefInf></Strd></RmtInf>
                          </TxDtls>
                          <TxDtls>
                            <Refs><AcctSvcrRef>TX-MAL-2</AcctSvcrRef></Refs>
                            <RmtInf><Strd><CdtrRefInf><Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp><Ref>%s</Ref></CdtrRefInf></Strd></RmtInf>
                          </TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(QR_IBAN, qrr, qrr);

        mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(missingTxAmtXml))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.title").value("ISO 20022 Message Rejected"));

        String inconsistentSumXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                  <BkToCstmrDbtCdtNtfctn>
                    <GrpHdr><MsgId>MSG-MAL-SUM</MsgId><CreDtTm>2026-12-02T14:05:00+01:00</CreDtTm></GrpHdr>
                    <Ntfctn>
                      <Id>NTF-MAL-2</Id>
                      <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">1200.00</Amt>
                        <CdtDbtInd>CRDT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                        <ValDt><Dt>2026-12-02</Dt></ValDt>
                        <NtryDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-SUM-1</AcctSvcrRef></Refs><Amt Ccy="CHF">500.00</Amt></TxDtls>
                          <TxDtls><Refs><AcctSvcrRef>TX-SUM-2</AcctSvcrRef></Refs><Amt Ccy="CHF">500.00</Amt></TxDtls>
                        </NtryDtls>
                      </Ntry>
                    </Ntfctn>
                  </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(QR_IBAN);

        mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(inconsistentSumXml))
                .andExpect(status().isUnprocessableContent());

        // Verify zero unintended DB or invoice mutations
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM import_batches", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM bank_transactions", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reconciliation_records", Integer.class)).isZero();
        assertThat(countJournalEntries()).isEqualTo(1); // Only original INVOICE_ISSUED

        mockMvc.perform(get("/api/v1/invoices/{id}", inv.id()))
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.paidAmount").value(0));

        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertAccountNet(tb, "1020", "0.00");
        assertAccountNet(tb, "1100", "1000.00");
    }

    @Test
    @DisplayName("Unsupported outgoing DBIT payments route to manual review instead of 6940 Bank Charges")
    void routesUnsupportedOutgoingDebitsToManualReviewWithoutPostingBankCharges() throws Exception {
        String debitStmtXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
                  <BkToCstmrStmt>
                    <GrpHdr><MsgId>MSG-DBIT-OUT-1</MsgId><CreDtTm>2026-12-02T22:00:00+01:00</CreDtTm></GrpHdr>
                    <Stmt>
                      <Id>STMT-DBIT-1</Id>
                      <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                      <Ntry>
                        <Amt Ccy="CHF">4500.00</Amt>
                        <CdtDbtInd>DBIT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                        <ValDt><Dt>2026-12-02</Dt></ValDt>
                        <AcctSvcrRef>TX-SUPPLIER-WIRE-1</AcctSvcrRef>
                        <BkTxCd><Domn><Cd>PMNT</Cd><Fmly><Cd>ICDT</Cd><SubFmlyCd>STDO</SubFmlyCd></Fmly></Domn></BkTxCd>
                        <AddtlNtryInf>Outgoing supplier payment</AddtlNtryInf>
                      </Ntry>
                      <Ntry>
                        <Amt Ccy="CHF">800.00</Amt>
                        <CdtDbtInd>DBIT</CdtDbtInd>
                        <Sts><Cd>BOOK</Cd></Sts>
                        <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                        <ValDt><Dt>2026-12-02</Dt></ValDt>
                        <AcctSvcrRef>TX-UNCODED-DBIT-1</AcctSvcrRef>
                        <AddtlNtryInf>Consulting fee payout</AddtlNtryInf>
                      </Ntry>
                    </Stmt>
                  </BkToCstmrStmt>
                </Document>
                """.formatted(QR_IBAN);

        MvcResult res = mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(debitStmtXml))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(2))
                .andExpect(jsonPath("$.records[0].outcome").value("IGNORED_NON_CREDIT"))
                .andExpect(jsonPath("$.records[0].requiresManualReview").value(true))
                .andExpect(jsonPath("$.records[0].journalEntryId").doesNotExist())
                .andExpect(jsonPath("$.records[1].outcome").value("IGNORED_NON_CREDIT"))
                .andExpect(jsonPath("$.records[1].requiresManualReview").value(true))
                .andExpect(jsonPath("$.records[1].journalEntryId").doesNotExist())
                .andReturn();

        // Zero bank charge postings (6940 == 0.00)
        assertThat(countJournalEntries()).isZero();
        TrialBalanceResponse tb = fetchTrialBalance(Currency.CHF);
        assertThat(tb.balanced()).isTrue();
        assertAccountNet(tb, "6940", "0.00");
        assertAccountNet(tb, "1020", "0.00");

        // Both appear in manual review queue with no invoice suggestions and close cleanly via /acknowledge
        mockMvc.perform(get("/api/v1/reconciliation/manual-review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].suggestions.length()").value(0));

        var recordsNode = objectMapper.readTree(res.getResponse().getContentAsString()).path("records");
        for (int i = 0; i < recordsNode.size(); i++) {
            String recId = recordsNode.get(i).path("id").asString();
            mockMvc.perform(post("/api/v1/reconciliation/manual-review/{id}/acknowledge", recId)
                            .header("X-Actor", "finance.reviewer")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"resolutionNote\":\"Handled in AP ledger\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.resolved").value(true));
        }

        mockMvc.perform(get("/api/v1/reconciliation/manual-review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    private InvoiceResponse issueInvoice(
            String number, String iban, ReferenceType refType, String ref, String amount, Currency currency
    ) throws Exception {
        IssueInvoiceRequest req = new IssueInvoiceRequest(
                number, iban, CREDITOR, DEBTOR, refType, ref, currency,
                new BigDecimal(amount), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31),
                "Invoice " + number
        );
        MvcResult res = mockMvc.perform(post("/api/v1/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), InvoiceResponse.class);
    }

    private TrialBalanceResponse fetchTrialBalance(Currency currency) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/ledger/trial-balance")
                        .param("currency", currency.name()))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readValue(res.getResponse().getContentAsString(), TrialBalanceResponse.class);
    }

    private void assertAccountNet(TrialBalanceResponse tb, String accountCode, String expectedNet) {
        var acc = tb.accounts().stream()
                .filter(a -> a.accountCode().equals(accountCode))
                .findFirst()
                .orElseThrow();
        assertThat(acc.netBalance())
                .as("Net balance for KMU account %s", accountCode)
                .isEqualByComparingTo(expectedNet);
    }

    private int countJournalEntries() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM journal_entries", Integer.class);
        return count == null ? 0 : count;
    }

    private double counterCount(String name) {
        Counter counter = meterRegistry.find(name).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private String txBlock(String acctSvcrRef, String amount, String ccy, String ind, String refType, String ref) {
        String tpXml = "QRR".equals(refType)
                ? "<Prtry>QRR</Prtry>"
                : "<Cd>SCOR</Cd>";
        return """
                <TxDtls>
                    <Refs><AcctSvcrRef>%s</AcctSvcrRef></Refs>
                    <Amt Ccy="%s">%s</Amt>
                    <CdtDbtInd>%s</CdtDbtInd>
                    <RmtInf><Strd><CdtrRefInf>
                        <Tp><CdOrPrtry>%s</CdOrPrtry></Tp>
                        <Ref>%s</Ref>
                    </CdtrRefInf></Strd></RmtInf>
                </TxDtls>
                """.formatted(acctSvcrRef, ccy, amount, ind, tpXml, ref);
    }

    private String sumTxBlockAmounts(List<String> txBlocks) {
        var pattern = java.util.regex.Pattern.compile("<Amt\\s+Ccy=\"[^\"]+\">([^<]+)</Amt>");
        BigDecimal total = BigDecimal.ZERO;
        for (String block : txBlocks) {
            var matcher = pattern.matcher(block);
            if (matcher.find()) {
                total = total.add(new BigDecimal(matcher.group(1).trim()));
            }
        }
        return total.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private String buildCamt054(String msgId, String accountIban, List<String> txBlocks) {
        String entryTotal = sumTxBlockAmounts(txBlocks);
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn>
                        <GrpHdr><MsgId>%s</MsgId><CreDtTm>2026-12-02T12:00:00+01:00</CreDtTm></GrpHdr>
                        <Ntfctn>
                            <Id>NTF-1</Id>
                            <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                            <Ntry>
                                <Amt Ccy="CHF">%s</Amt>
                                <CdtDbtInd>CRDT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                                <ValDt><Dt>2026-12-02</Dt></ValDt>
                                <NtryDtls>%s</NtryDtls>
                            </Ntry>
                        </Ntfctn>
                    </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(msgId, accountIban, entryTotal, String.join("\n", txBlocks));
    }

    private String buildCamt054NoRef(String msgId, String accountIban, String bankRef, String amount, String ccy) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn>
                        <GrpHdr><MsgId>%s</MsgId><CreDtTm>2026-12-02T13:00:00+01:00</CreDtTm></GrpHdr>
                        <Ntfctn>
                            <Id>NTF-NOREF</Id>
                            <Acct><Id><IBAN>%s</IBAN></Id><Ccy>%s</Ccy></Acct>
                            <Ntry>
                                <Amt Ccy="%s">%s</Amt>
                                <CdtDbtInd>CRDT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                                <ValDt><Dt>2026-12-02</Dt></ValDt>
                                <AcctSvcrRef>%s</AcctSvcrRef>
                                <AddtlNtryInf>Wire transfer without QR reference</AddtlNtryInf>
                            </Ntry>
                        </Ntfctn>
                    </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(msgId, accountIban, ccy, ccy, amount, bankRef);
    }

    private String buildCamt053(
            String msgId, String accountIban, List<String> creditTxBlocks,
            String feeRef, String feeAmt, String feeCcy
    ) {
        String creditTotal = sumTxBlockAmounts(creditTxBlocks);
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
                    <BkToCstmrStmt>
                        <GrpHdr><MsgId>%s</MsgId><CreDtTm>2026-12-02T22:00:00+01:00</CreDtTm></GrpHdr>
                        <Stmt>
                            <Id>STMT-1</Id>
                            <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                            <Ntry>
                                <Amt Ccy="CHF">%s</Amt>
                                <CdtDbtInd>CRDT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                                <ValDt><Dt>2026-12-02</Dt></ValDt>
                                <NtryDtls>%s</NtryDtls>
                            </Ntry>
                            <Ntry>
                                <Amt Ccy="%s">%s</Amt>
                                <CdtDbtInd>DBIT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                                <ValDt><Dt>2026-12-02</Dt></ValDt>
                                <AcctSvcrRef>%s</AcctSvcrRef>
                                <BkTxCd><Domn><Cd>ACMT</Cd><Fmly><Cd>MDOP</Cd><SubFmlyCd>CHRG</SubFmlyCd></Fmly></Domn></BkTxCd>
                                <AddtlNtryInf>Bank fee</AddtlNtryInf>
                            </Ntry>
                        </Stmt>
                    </BkToCstmrStmt>
                </Document>
                """.formatted(msgId, accountIban, creditTotal, String.join("\n", creditTxBlocks), feeCcy, feeAmt, feeRef);
    }
}
