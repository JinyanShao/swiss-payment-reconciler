package ch.jinyanshao.reconciler.concurrency;

import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.InvoiceResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.TrialBalanceResponse;
import ch.jinyanshao.reconciler.concurrency.ConcurrencyLabSupport.ReadBarrierController;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import static ch.jinyanshao.reconciler.concurrency.ConcurrencyLabSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfSystemProperty(named = "pg16.lab", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
@Import(Pg16MatrixPool10Test.BarrierConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=${pg16.url:jdbc:postgresql://127.0.0.1:55433/reconciler_lab16}",
        "spring.datasource.username=${pg16.user:reconciler}",
        "spring.datasource.password=${pg16.password:reconciler}",
        "spring.datasource.hikari.maximum-pool-size=10",
        "reconciler.concurrency.optimistic-lock-max-retries=5",
        "logging.level.root=WARN",
        "logging.level.ch.jinyanshao.reconciler=WARN"
})
class Pg16MatrixPool10Test {

    @TestConfiguration
    static class BarrierConfig {
        @Bean ReadBarrierController pg16Pool10Barrier() { return new ReadBarrierController(); }
        @Bean static BeanPostProcessor pg16Pool10PP(ReadBarrierController c) { return invoiceReadBarrierPostProcessor(c); }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper om;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private ReadBarrierController barrier;

    @Test
    void pool10_multiRoundMatrix_and_fixesVerification() throws Exception {
        // 3 rounds x unbarriered (N=2,10,50) + barriered (N=2,10)
        for (int round = 1; round <= 3; round++) {
            for (int n : new int[]{2, 10, 50}) {
                runPartial("UNBARRIERED", round, n, false);
            }
            for (int n : new int[]{2, 10}) {
                runPartial("BARRIER", round, n, true);
            }
        }

        // Verify EXP6B fixed: concurrent retries of FAILED batch -> only 1 wins CAS claim, exact processed=1, dup=0
        for (int round = 1; round <= 3; round++) {
            resetDb(jdbc);
            String qrr = qrr(3600 + round);
            InvoiceResponse inv = issueInvoice(mockMvc, om, "INV-FB-" + round, qrr, "200.00");
            String xml = camt054("MSG-FB-" + round, "TX-FB-" + round, "200.00", qrr);
            String sha = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(xml.getBytes(StandardCharsets.UTF_8)));
            jdbc.update(
                    "INSERT INTO import_batches (id, file_name, file_sha256, status, message_type, message_id, "
                            + "account_iban, creation_timestamp, total_entries, processed_entries, duplicate_entries, imported_at) "
                            + "VALUES (?, 'failed.xml', ?, 'FAILED', 'CAMT_054_001_08', ?, ?, now(), 1, 0, 0, now())",
                    UUID.randomUUID(), sha, "MSG-FB-" + round, QR_IBAN);

            List<MvcResult> res = fireConcurrentIndexed(10, i -> mockMvc.perform(
                    post("/api/v1/reconciliation/import/xml")
                            .contentType(MediaType.APPLICATION_XML)
                            .content(xml)).andReturn());
            Integer proc = jdbc.queryForObject("SELECT processed_entries FROM import_batches", Integer.class);
            Integer dups = jdbc.queryForObject("SELECT duplicate_entries FROM import_batches", Integer.class);
            String st = jdbc.queryForObject("SELECT status FROM import_batches", String.class);
            TrialBalanceResponse tb = getTrialBalance(mockMvc, om);
            InvoiceResponse settled = getInvoice(mockMvc, om, inv.id());

            assertThat(st).isEqualTo("COMPLETED");
            assertThat(proc).isEqualTo(1);
            assertThat(dups).isEqualTo(0);
            assertThat(settled.paidAmount()).isEqualByComparingTo("200.00");
            assertThat(tb.balanced()).isTrue();

            Map<String, Object> m = new TreeMap<>();
            m.put("experiment", "PG16_EXP6B_FAILED_BATCH_CONCURRENT_RETRY_FIXED");
            m.put("round", round);
            m.put("concurrency", 10);
            m.put("statuses", statusHistogram(res));
            m.put("replayResponses", countReplayTrue(res, om));
            m.put("batchStatus", st);
            m.put("batchProcessed", proc);
            m.put("batchDuplicates", dups);
            m.put("audit", ledgerAudit(jdbc, tb));
            record(om, m);
        }

        // EXP6C: Normal sequential FAILED batch retry with 2 tx (TX1 already committed in same batch, TX2 missing)
        resetDb(jdbc);
        String qrr1 = qrr(3701);
        String qrr2 = qrr(3702);
        issueInvoice(mockMvc, om, "INV-SEQ1", qrr1, "100.00");
        issueInvoice(mockMvc, om, "INV-SEQ2", qrr2, "150.00");
        String xmlTwo = camt054TwoTx("MSG-SEQ-2", "TX-SEQ-1", "100.00", qrr1, "TX-SEQ-2", "150.00", qrr2);
        String shaTwo = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(xmlTwo.getBytes(StandardCharsets.UTF_8)));
        UUID batchId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO import_batches (id, file_name, file_sha256, status, message_type, message_id, "
                        + "account_iban, creation_timestamp, total_entries, processed_entries, duplicate_entries, imported_at) "
                        + "VALUES (?, 'partial-fail.xml', ?, 'FAILED', 'CAMT_054_001_08', 'MSG-SEQ-2', ?, now(), 2, 1, 0, now())",
                batchId, shaTwo, QR_IBAN);
        UUID tx1Id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO bank_transactions (id, batch_id, account_iban, idempotency_key, message_type, bank_tx_reference, "
                        + "credit_debit_indicator, reversal, booking_date, value_date, currency, amount, reference_type, "
                        + "raw_reference, normalized_reference, imported_at) "
                        + "VALUES (?, ?, ?, 'REF:TX-SEQ-1', 'CAMT_054_001_08', 'TX-SEQ-1', 'CRDT', false, "
                        + "'2026-12-02', '2026-12-02', 'CHF', 100.00, 'QRR', ?, ?, now())",
                tx1Id, batchId, QR_IBAN, qrr1, qrr1);

        mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(xmlTwo))
                .andExpect(status().isOk());
        Integer procSeq = jdbc.queryForObject("SELECT processed_entries FROM import_batches", Integer.class);
        Integer dupSeq = jdbc.queryForObject("SELECT duplicate_entries FROM import_batches", Integer.class);
        assertThat(procSeq).isEqualTo(2);
        assertThat(dupSeq).isEqualTo(0);

        Map<String, Object> m6c = new TreeMap<>();
        m6c.put("experiment", "PG16_EXP6C_SEQUENTIAL_FAILED_BATCH_RESUME_NO_DOUBLE_COUNT");
        m6c.put("totalEntries", 2);
        m6c.put("batchProcessed", procSeq);
        m6c.put("batchDuplicates", dupSeq);
        m6c.put("sumEqualsTotal", (procSeq + dupSeq) == 2);
        record(om, m6c);

        // EXP7C: Forced-barrier auto camt.054 vs manual allocation hitting SAME invoice (3 rounds!)
        for (int round = 1; round <= 3; round++) {
            resetDb(jdbc);
            String qrr7c = qrr(3800 + round);
            InvoiceResponse target = issueInvoice(mockMvc, om, "INV-MIX-" + round, qrr7c, "1000.00");
            MvcResult imp = mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                            .contentType(MediaType.APPLICATION_XML)
                            .content(camt054NoRef("MSG-MIX-NR-" + round, "TX-MIX-NR-" + round, "400.00")))
                    .andExpect(status().isOk())
                    .andReturn();
            String recId = om.readTree(imp.getResponse().getContentAsString())
                    .path("records").get(0).path("id").asString();
            String autoXml = camt054("MSG-MIX-AUTO-" + round, "TX-MIX-AUTO-" + round, "600.00", qrr7c);

            double c0 = counterValue(meterRegistry, "reconciler.optimistic_lock.conflicts");
            double r0 = counterValue(meterRegistry, "reconciler.optimistic_lock.retries");
            double e0 = counterValue(meterRegistry, "reconciler.optimistic_lock.exhausted");

            barrier.arm(2, true);
            List<MvcResult> mixRes;
            try {
                mixRes = fireConcurrentIndexed(2, i -> {
                    if (i == 0) {
                        return mockMvc.perform(post("/api/v1/reconciliation/import/xml")
                                .contentType(MediaType.APPLICATION_XML)
                                .content(autoXml)).andReturn();
                    }
                    return mockMvc.perform(post("/api/v1/reconciliation/manual-review/{id}/allocate", recId)
                            .header("X-Actor", "alice")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(om.writeValueAsString(allocReq(target.id(), "mix")))).andReturn();
                });
            } finally {
                barrier.disarm();
            }

            long conflicts = (long) (counterValue(meterRegistry, "reconciler.optimistic_lock.conflicts") - c0);
            long retries = (long) (counterValue(meterRegistry, "reconciler.optimistic_lock.retries") - r0);
            long exhausted = (long) (counterValue(meterRegistry, "reconciler.optimistic_lock.exhausted") - e0);
            InvoiceResponse settled = getInvoice(mockMvc, om, target.id());
            TrialBalanceResponse tb = getTrialBalance(mockMvc, om);

            Map<String, Object> m = new TreeMap<>();
            m.put("experiment", "PG16_EXP7C_FORCED_AUTO_VS_MANUAL_SAME_INVOICE");
            m.put("round", round);
            m.put("autoStatus", mixRes.get(0).getResponse().getStatus());
            m.put("manualStatus", mixRes.get(1).getResponse().getStatus());
            m.put("autoConflicts", conflicts);
            m.put("autoRetries", retries);
            m.put("autoExhausted", exhausted);
            m.put("invoiceStatus", settled.status());
            m.put("invoicePaid", settled.paidAmount().toPlainString());
            m.put("audit", ledgerAudit(jdbc, tb));
            record(om, m);
        }
    }

    private void runPartial(String mode, int round, int n, boolean useBarrier) throws Exception {
        resetDb(jdbc);
        String qrr = qrr(4000 + round * 100 + n);
        InvoiceResponse inv = issueInvoice(mockMvc, om, "INV-P10-" + mode + "-" + round + "-" + n, qrr, (n * 10) + ".00");
        List<String> payloads = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            payloads.add(camt054("MSG-P10-" + mode + "-" + round + "-" + n + "-" + i,
                    "TX-P10-" + mode + "-" + round + "-" + n + "-" + i, "10.00", qrr));
        }
        double c0 = counterValue(meterRegistry, "reconciler.optimistic_lock.conflicts");
        double r0 = counterValue(meterRegistry, "reconciler.optimistic_lock.retries");
        double e0 = counterValue(meterRegistry, "reconciler.optimistic_lock.exhausted");

        if (useBarrier) barrier.arm(n);
        else barrier.disarm();
        long t0 = System.nanoTime();
        List<MvcResult> results;
        try {
            results = fireConcurrentIndexed(n, i -> mockMvc.perform(
                    post("/api/v1/reconciliation/import/xml")
                            .contentType(MediaType.APPLICATION_XML)
                            .content(payloads.get(i))).andReturn());
        } finally {
            barrier.disarm();
        }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        long conflicts = (long) (counterValue(meterRegistry, "reconciler.optimistic_lock.conflicts") - c0);
        long retries = (long) (counterValue(meterRegistry, "reconciler.optimistic_lock.retries") - r0);
        long exhausted = (long) (counterValue(meterRegistry, "reconciler.optimistic_lock.exhausted") - e0);
        assertThat(conflicts).isEqualTo(retries + exhausted);

        InvoiceResponse settled = getInvoice(mockMvc, om, inv.id());
        TrialBalanceResponse tb = getTrialBalance(mockMvc, om);
        Map<String, Object> m = new TreeMap<>();
        m.put("experiment", "PG16_MATRIX");
        m.put("mode", mode);
        m.put("poolSize", 10);
        m.put("maxAttempts", 5);
        m.put("round", round);
        m.put("concurrency", n);
        m.put("elapsedMs", elapsedMs);
        m.put("statuses", statusHistogram(results));
        m.put("conflicts", conflicts);
        m.put("actualRetries", retries);
        m.put("exhausted", exhausted);
        m.put("invoicePaid", settled.paidAmount().toPlainString());
        m.put("invoiceVersion", settled.version());
        m.put("audit", ledgerAudit(jdbc, tb));
        record(om, m);
    }
}
