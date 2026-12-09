package ch.jinyanshao.reconciler.application.service;

import ch.jinyanshao.reconciler.application.port.in.ImportReconciliationResult;
import ch.jinyanshao.reconciler.application.port.out.SandboxResetPort;
import ch.jinyanshao.reconciler.application.service.SandboxApplicationService.SandboxSeedSummary;
import ch.jinyanshao.reconciler.domain.model.ImportBatch;
import ch.jinyanshao.reconciler.domain.model.ImportBatchStatus;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import ch.jinyanshao.reconciler.domain.model.SwissIban;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SandboxApplicationServiceTest {

    @Mock
    private SandboxResetPort sandboxResetPort;

    @Mock
    private InvoiceApplicationService invoiceService;

    @Mock
    private ReconciliationApplicationService reconciliationService;

    private SandboxApplicationService service;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);
        service = new SandboxApplicationService(sandboxResetPort, invoiceService, reconciliationService, fixedClock);
    }

    @Test
    @DisplayName("resetEmpty truncates transactional tables via port")
    void resetEmptyDelegatesToPort() {
        service.resetEmpty();
        verify(sandboxResetPort).resetTransactionalData();
    }

    @Test
    @DisplayName("seedDemoDataset resets tables, issues 4 Swiss invoices, and imports initial camt.054 batch")
    void seedDemoDatasetIssuesFourInvoicesAndImportsBatch() {
        when(invoiceService.issueInvoice(any())).thenReturn(mock(Invoice.class));
        UUID batchId = UUID.randomUUID();
        ImportBatch batch = new ImportBatch(
                batchId,
                "seed-camt054-intraday.xml",
                "a".repeat(64),
                ImportBatchStatus.COMPLETED,
                Iso20022MessageType.CAMT_054_001_08,
                "MSG-SEED-CAMT054-001",
                SwissIban.of("CH4431999123000889012"),
                Instant.parse("2026-12-09T09:15:00Z"),
                3,
                3,
                0,
                Instant.parse("2026-12-09T10:00:00Z")
        );
        when(reconciliationService.importAndReconcile(eq("seed-camt054-intraday.xml"), any(byte[].class)))
                .thenReturn(new ImportReconciliationResult(batch, false, List.of()));

        SandboxSeedSummary summary = service.seedDemoDataset();

        verify(sandboxResetPort).resetTransactionalData();
        verify(invoiceService, times(4)).issueInvoice(any());
        verify(reconciliationService).importAndReconcile(eq("seed-camt054-intraday.xml"), any(byte[].class));
        assertThat(summary.seededInvoices()).isEqualTo(4);
        assertThat(summary.initialBatchId()).isEqualTo(batchId);
    }
}
