package ch.jinyanshao.reconciler.concurrency;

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
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

final class ConcurrencyLabSupport {

    static final String QR_IBAN = "CH4431999123000889012";
    static final AddressDto CREDITOR = new AddressDto(
            "Acme SA", "Rue Exemple", "10", "1000", "Ville Exemple", "CH");
    static final AddressDto DEBTOR = new AddressDto(
            "Example GmbH", "Musterstrasse", "22", "8000", "Musterstadt", "CH");
    static final Path METRICS_FILE = Path.of(System.getProperty(
            "lab.metrics.file",
            "target/pg16_after_metrics.jsonl"));

    private ConcurrencyLabSupport() {
    }

    static final class ReadBarrierController {
        private volatile CyclicBarrier activeBarrier;
        private volatile boolean hookFindById;
        private final Set<Long> passedThreads = ConcurrentHashMap.newKeySet();

        void arm(int parties) {
            arm(parties, false);
        }

        void arm(int parties, boolean includeFindById) {
            passedThreads.clear();
            hookFindById = includeFindById;
            activeBarrier = new CyclicBarrier(parties);
        }

        void disarm() {
            activeBarrier = null;
            hookFindById = false;
            passedThreads.clear();
        }

        void awaitIfArmed(String methodName) {
            CyclicBarrier barrier = activeBarrier;
            if (barrier == null) {
                return;
            }
            boolean match = "findByReference".equals(methodName)
                    || (hookFindById && "findById".equals(methodName));
            if (!match) {
                return;
            }
            long tid = Thread.currentThread().threadId();
            if (!passedThreads.add(tid)) {
                return;
            }
            try {
                barrier.await(20, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException("Forced read barrier failed or timed out on " + methodName, ex);
            }
        }
    }

    static BeanPostProcessor invoiceReadBarrierPostProcessor(ReadBarrierController controller) {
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
                                    controller.awaitIfArmed(method.getName());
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

    private static final Set<String> ALLOWED_LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1");
    private static final Pattern ALLOWED_TEST_DB_NAME =
            Pattern.compile("(?i)(^test$|^reconciler_lab[0-9a-z_]*$|.*_(test|lab)[0-9]*$)");

    static void resetDb(JdbcTemplate jdbcTemplate) {
        assertIsolatedTestDatabase(jdbcTemplate);
        jdbcTemplate.execute(
                "TRUNCATE TABLE reconciliation_records, journal_lines, journal_entries, "
                        + "bank_transactions, import_batches, invoices RESTART IDENTITY CASCADE");
    }

    static void assertIsolatedTestDatabase(JdbcTemplate jdbcTemplate) {
        String jdbcUrl = jdbcTemplate.execute((ConnectionCallback<String>) conn -> conn.getMetaData().getURL());
        String currentDb = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        validateDatabaseTarget(jdbcUrl, currentDb);
    }

    static void validateDatabaseTarget(String jdbcUrl, String currentDatabase) {
        if (jdbcUrl == null || jdbcUrl.isBlank() || !jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new IllegalStateException(
                    "Refusing to truncate database: expected jdbc:postgresql:// URL but got " + jdbcUrl);
        }
        if (currentDatabase == null || currentDatabase.isBlank()) {
            throw new IllegalStateException("Refusing to truncate database: current_database() returned empty");
        }
        String withoutPrefix = jdbcUrl.substring("jdbc:".length());
        int queryIdx = withoutPrefix.indexOf('?');
        String authorityAndPath = queryIdx >= 0 ? withoutPrefix.substring(0, queryIdx) : withoutPrefix;
        if (authorityAndPath.contains(",")) {
            throw new IllegalStateException(
                    "Refusing to truncate database: multi-host JDBC URL is not allowed: " + jdbcUrl);
        }
        URI uri;
        try {
            uri = URI.create(authorityAndPath);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                    "Refusing to truncate database: unparseable JDBC URL: " + jdbcUrl, ex);
        }
        String host = uri.getHost();
        if (host == null) {
            throw new IllegalStateException(
                    "Refusing to truncate database: missing host in JDBC URL: " + jdbcUrl);
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (normalizedHost.startsWith("[") && normalizedHost.endsWith("]")) {
            normalizedHost = normalizedHost.substring(1, normalizedHost.length() - 1);
        }
        if (!ALLOWED_LOOPBACK_HOSTS.contains(normalizedHost)) {
            throw new IllegalStateException(
                    "Refusing to truncate non-loopback database host: " + host);
        }
        int port = uri.getPort();
        if (port <= 0 || port == 5432) {
            throw new IllegalStateException(
                    "Refusing to truncate database on default/unspecified port (expected ephemeral Testcontainers "
                            + "or isolated non-5432 port): " + port);
        }
        String rawPath = uri.getPath();
        String urlDb = (rawPath == null || rawPath.length() <= 1) ? "" : rawPath.substring(1);
        if (urlDb.isBlank() || urlDb.contains("/")) {
            throw new IllegalStateException(
                    "Refusing to truncate database: invalid database path in JDBC URL: " + jdbcUrl);
        }
        if (!urlDb.equals(currentDatabase)) {
            throw new IllegalStateException(
                    "Refusing to truncate database: URL database '%s' does not match current_database() '%s'"
                            .formatted(urlDb, currentDatabase));
        }
        if (!ALLOWED_TEST_DB_NAME.matcher(currentDatabase).matches()) {
            throw new IllegalStateException(
                    "Refusing to truncate non-test database name '%s' (expected 'test' or *_test / *_lab / reconciler_lab*)"
                            .formatted(currentDatabase));
        }
    }

    static double counterValue(MeterRegistry registry, String name) {
        Counter c = registry.find(name).counter();
        return c == null ? 0.0 : c.count();
    }

    static InvoiceResponse issueInvoice(
            MockMvc mockMvc, ObjectMapper om, String number, String qrr, String amount
    ) throws Exception {
        IssueInvoiceRequest req = new IssueInvoiceRequest(
                number, QR_IBAN, CREDITOR, DEBTOR, ReferenceType.QRR, qrr, Currency.CHF,
                new BigDecimal(amount), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31),
                "Lab " + number);
        MvcResult res = mockMvc.perform(post("/api/v1/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andReturn();
        return om.readValue(res.getResponse().getContentAsString(), InvoiceResponse.class);
    }

    static InvoiceResponse getInvoice(MockMvc mockMvc, ObjectMapper om, UUID id) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/invoices/{id}", id))
                .andExpect(status().isOk())
                .andReturn();
        return om.readValue(res.getResponse().getContentAsString(), InvoiceResponse.class);
    }

    static TrialBalanceResponse getTrialBalance(MockMvc mockMvc, ObjectMapper om) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/ledger/trial-balance").param("currency", "CHF"))
                .andExpect(status().isOk())
                .andReturn();
        return om.readValue(res.getResponse().getContentAsString(), TrialBalanceResponse.class);
    }

    static String accountNet(TrialBalanceResponse tb, String code) {
        return tb.accounts().stream()
                .filter(a -> a.accountCode().equals(code))
                .findFirst()
                .map(a -> a.netBalance().toPlainString())
                .orElse("MISSING");
    }

    static String qrr(int suffix) {
        return ReferenceChecksumValidator.generateQrReference("2100000000000000000000" + String.format("%04d", suffix));
    }

    static String camt054(String msgId, String txRef, String amount, String qrr) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn>
                        <GrpHdr><MsgId>%s</MsgId><CreDtTm>2026-12-02T12:00:00+01:00</CreDtTm></GrpHdr>
                        <Ntfctn>
                            <Id>NTF-%s</Id>
                            <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                            <Ntry>
                                <Amt Ccy="CHF">%s</Amt>
                                <CdtDbtInd>CRDT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                                <ValDt><Dt>2026-12-02</Dt></ValDt>
                                <NtryDtls>
                                    <TxDtls>
                                        <Refs><AcctSvcrRef>%s</AcctSvcrRef></Refs>
                                        <Amt Ccy="CHF">%s</Amt>
                                        <CdtDbtInd>CRDT</CdtDbtInd>
                                        <RmtInf><Strd><CdtrRefInf>
                                            <Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp>
                                            <Ref>%s</Ref>
                                        </CdtrRefInf></Strd></RmtInf>
                                    </TxDtls>
                                </NtryDtls>
                            </Ntry>
                        </Ntfctn>
                    </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(msgId, msgId, QR_IBAN, amount, txRef, amount, qrr);
    }

    static String camt054TwoTx(
            String msgId, String txRef1, String amt1, String qrr1, String txRef2, String amt2, String qrr2
    ) {
        BigDecimal total = new BigDecimal(amt1).add(new BigDecimal(amt2));
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn>
                        <GrpHdr><MsgId>%s</MsgId><CreDtTm>2026-12-02T12:00:00+01:00</CreDtTm></GrpHdr>
                        <Ntfctn>
                            <Id>NTF-%s</Id>
                            <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                            <Ntry>
                                <Amt Ccy="CHF">%s</Amt>
                                <CdtDbtInd>CRDT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                                <ValDt><Dt>2026-12-02</Dt></ValDt>
                                <NtryDtls>
                                    <TxDtls>
                                        <Refs><AcctSvcrRef>%s</AcctSvcrRef></Refs>
                                        <Amt Ccy="CHF">%s</Amt>
                                        <CdtDbtInd>CRDT</CdtDbtInd>
                                        <RmtInf><Strd><CdtrRefInf>
                                            <Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp>
                                            <Ref>%s</Ref>
                                        </CdtrRefInf></Strd></RmtInf>
                                    </TxDtls>
                                    <TxDtls>
                                        <Refs><AcctSvcrRef>%s</AcctSvcrRef></Refs>
                                        <Amt Ccy="CHF">%s</Amt>
                                        <CdtDbtInd>CRDT</CdtDbtInd>
                                        <RmtInf><Strd><CdtrRefInf>
                                            <Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp>
                                            <Ref>%s</Ref>
                                        </CdtrRefInf></Strd></RmtInf>
                                    </TxDtls>
                                </NtryDtls>
                            </Ntry>
                        </Ntfctn>
                    </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(msgId, msgId, QR_IBAN, total.toPlainString(), txRef1, amt1, qrr1, txRef2, amt2, qrr2);
    }

    static String camt054NoRef(String msgId, String txRef, String amount) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
                    <BkToCstmrDbtCdtNtfctn>
                        <GrpHdr><MsgId>%s</MsgId><CreDtTm>2026-12-02T13:00:00+01:00</CreDtTm></GrpHdr>
                        <Ntfctn>
                            <Id>NTF-%s</Id>
                            <Acct><Id><IBAN>%s</IBAN></Id><Ccy>CHF</Ccy></Acct>
                            <Ntry>
                                <Amt Ccy="CHF">%s</Amt>
                                <CdtDbtInd>CRDT</CdtDbtInd>
                                <Sts><Cd>BOOK</Cd></Sts>
                                <BookgDt><Dt>2026-12-02</Dt></BookgDt>
                                <ValDt><Dt>2026-12-02</Dt></ValDt>
                                <AcctSvcrRef>%s</AcctSvcrRef>
                                <AddtlNtryInf>Wire without reference</AddtlNtryInf>
                            </Ntry>
                        </Ntfctn>
                    </BkToCstmrDbtCdtNtfctn>
                </Document>
                """.formatted(msgId, msgId, QR_IBAN, amount, txRef);
    }

    static Map<String, Object> ledgerAudit(JdbcTemplate jdbc, TrialBalanceResponse tb) {
        BigDecimal sqlDebit = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM journal_lines WHERE entry_side='DEBIT' AND currency='CHF'",
                BigDecimal.class);
        BigDecimal sqlCredit = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM journal_lines WHERE entry_side='CREDIT' AND currency='CHF'",
                BigDecimal.class);
        Integer txCount = jdbc.queryForObject("SELECT COUNT(*) FROM bank_transactions", Integer.class);
        Integer reconCount = jdbc.queryForObject("SELECT COUNT(*) FROM reconciliation_records", Integer.class);
        Integer jeCount = jdbc.queryForObject("SELECT COUNT(*) FROM journal_entries", Integer.class);
        Integer failedBatches = jdbc.queryForObject(
                "SELECT COUNT(*) FROM import_batches WHERE status='FAILED'", Integer.class);
        Integer completedBatches = jdbc.queryForObject(
                "SELECT COUNT(*) FROM import_batches WHERE status='COMPLETED'", Integer.class);
        Integer inProgressBatches = jdbc.queryForObject(
                "SELECT COUNT(*) FROM import_batches WHERE status='IN_PROGRESS'", Integer.class);
        Integer orphanBatches = jdbc.queryForObject(
                "SELECT COUNT(*) FROM import_batches b WHERE b.status='COMPLETED' AND b.processed_entries=1 "
                        + "AND NOT EXISTS (SELECT 1 FROM bank_transactions t WHERE t.batch_id=b.id)",
                Integer.class);
        Map<String, Object> m = new TreeMap<>();
        m.put("sqlDebit", sqlDebit.toPlainString());
        m.put("sqlCredit", sqlCredit.toPlainString());
        m.put("sqlBalanced", sqlDebit.compareTo(sqlCredit) == 0);
        m.put("tbBalanced", tb.balanced());
        m.put("acct1020", accountNet(tb, "1020"));
        m.put("acct1090", accountNet(tb, "1090"));
        m.put("acct1100", accountNet(tb, "1100"));
        m.put("acct2050", accountNet(tb, "2050"));
        m.put("acct3000", accountNet(tb, "3000"));
        m.put("bankTxCount", txCount);
        m.put("reconCount", reconCount);
        m.put("journalEntryCount", jeCount);
        m.put("completedBatches", completedBatches);
        m.put("failedBatches", failedBatches);
        m.put("inProgressBatches", inProgressBatches);
        m.put("orphanCompletedBatches", orphanBatches);
        return m;
    }

    static synchronized void record(ObjectMapper om, Map<String, Object> data) {
        try {
            Files.createDirectories(METRICS_FILE.getParent());
            String line = om.writeValueAsString(data) + "\n";
            Files.writeString(METRICS_FILE, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            System.out.println("PG16_METRIC " + line.trim());
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write lab metrics", ex);
        }
    }

    static List<MvcResult> fireConcurrentIndexed(int n, IndexedTask task) throws Exception {
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>(n);
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            for (int i = 0; i < n; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.run(idx);
                }));
            }
            ready.await(20, TimeUnit.SECONDS);
            start.countDown();
            List<MvcResult> results = new ArrayList<>(n);
            for (Future<MvcResult> f : futures) {
                results.add(f.get(60, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    static Map<Integer, Integer> statusHistogram(List<MvcResult> results) {
        Map<Integer, Integer> hist = new TreeMap<>();
        for (MvcResult res : results) {
            hist.merge(res.getResponse().getStatus(), 1, Integer::sum);
        }
        return hist;
    }

    static int countReplayTrue(List<MvcResult> results, ObjectMapper om) {
        int replays = 0;
        for (MvcResult res : results) {
            if (res.getResponse().getStatus() == 200) {
                try {
                    JsonNode root = om.readTree(res.getResponse().getContentAsString());
                    if (root.path("idempotentReplay").asBoolean(false)) {
                        replays++;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return replays;
    }

    static int countDuplicateEntries(List<MvcResult> results, ObjectMapper om) {
        int dups = 0;
        for (MvcResult res : results) {
            if (res.getResponse().getStatus() == 200) {
                try {
                    JsonNode root = om.readTree(res.getResponse().getContentAsString());
                    dups += root.path("batch").path("duplicateEntries").asInt(0);
                } catch (Exception ignored) {
                }
            }
        }
        return dups;
    }

    static boolean anyLeakedJpaEntity(List<MvcResult> results) {
        for (MvcResult res : results) {
            try {
                if (res.getResponse().getContentAsString().contains("JpaEntity")) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    @FunctionalInterface
    interface IndexedTask {
        MvcResult run(int index) throws Exception;
    }

    static ManualAllocationRequest allocReq(UUID invoiceId, String note) {
        return new ManualAllocationRequest(invoiceId, note);
    }
}
