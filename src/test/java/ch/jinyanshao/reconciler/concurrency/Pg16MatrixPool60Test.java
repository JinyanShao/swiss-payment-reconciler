package ch.jinyanshao.reconciler.concurrency;

import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.InvoiceResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.TrialBalanceResponse;
import ch.jinyanshao.reconciler.concurrency.ConcurrencyLabSupport.ReadBarrierController;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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

@EnabledIfSystemProperty(named = "pg16.lab", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
@Import(Pg16MatrixPool60Test.BarrierConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=${pg16.url:jdbc:postgresql://127.0.0.1:55433/reconciler_lab16}",
        "spring.datasource.username=${pg16.user:reconciler}",
        "spring.datasource.password=${pg16.password:reconciler}",
        "spring.datasource.hikari.maximum-pool-size=60",
        "reconciler.concurrency.optimistic-lock-max-retries=5",
        "logging.level.root=WARN",
        "logging.level.ch.jinyanshao.reconciler=WARN"
})
class Pg16MatrixPool60Test {

    @TestConfiguration
    static class BarrierConfig {
        @Bean ReadBarrierController pg16Pool60Barrier() { return new ReadBarrierController(); }
        @Bean static BeanPostProcessor pg16Pool60PP(ReadBarrierController c) { return invoiceReadBarrierPostProcessor(c); }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper om;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private ReadBarrierController barrier;

    @Test
    void pool60_multiRoundMatrix() throws Exception {
        for (int round = 1; round <= 3; round++) {
            for (int n : new int[]{2, 10, 50}) {
                runPartial("UNBARRIERED", round, n, false);
                runPartial("BARRIER", round, n, true);
            }
        }
    }

    private void runPartial(String mode, int round, int n, boolean useBarrier) throws Exception {
        resetDb(jdbc);
        String qrr = qrr(5000 + round * 100 + n);
        InvoiceResponse inv = issueInvoice(mockMvc, om, "INV-P60-" + mode + "-" + round + "-" + n, qrr, (n * 10) + ".00");
        List<String> payloads = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            payloads.add(camt054("MSG-P60-" + mode + "-" + round + "-" + n + "-" + i,
                    "TX-P60-" + mode + "-" + round + "-" + n + "-" + i, "10.00", qrr));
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
        m.put("poolSize", 60);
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
