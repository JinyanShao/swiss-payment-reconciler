package ch.jinyanshao.reconciler.adapter.in.web;

import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.AcknowledgeReviewRequest;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.ImportBatchResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.ImportReconciliationResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.ManualAllocationRequest;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.ManualReviewItemResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.ReconciliationRecordResponse;
import ch.jinyanshao.reconciler.application.port.in.ImportReconciliationResult;
import ch.jinyanshao.reconciler.application.service.ManualResolutionApplicationService;
import ch.jinyanshao.reconciler.application.service.ReconciliationApplicationService;
import ch.jinyanshao.reconciler.domain.exception.Iso20022ParsingException;
import ch.jinyanshao.reconciler.domain.model.ReconciliationRecord;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/reconciliation")
@Tag(name = "ISO 20022 Reconciliation", description = "Import camt.054 / camt.053 statements and resolve exceptions")
public class ReconciliationController {

    private final ReconciliationApplicationService reconciliationService;
    private final ManualResolutionApplicationService manualResolutionService;
    private final int maxPayloadBytes;

    public ReconciliationController(
            ReconciliationApplicationService reconciliationService,
            ManualResolutionApplicationService manualResolutionService,
            @Value("${reconciler.iso20022.max-payload-bytes:5242880}") int maxPayloadBytes
    ) {
        this.reconciliationService = reconciliationService;
        this.manualResolutionService = manualResolutionService;
        this.maxPayloadBytes = maxPayloadBytes;
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload ISO 20022 camt.054.001.08 or camt.053.001.08 XML file for idempotent reconciliation")
    public ImportReconciliationResponse importMultipart(@RequestPart("file") MultipartFile file) throws IOException {
        byte[] payload = readBounded(file.getInputStream());
        ImportReconciliationResult result = reconciliationService.importAndReconcile(
                file.getOriginalFilename(),
                payload
        );
        return toResponse(result);
    }

    @PostMapping(
            value = "/import/xml",
            consumes = {MediaType.APPLICATION_XML_VALUE, MediaType.TEXT_XML_VALUE}
    )
    @Operation(summary = "Submit raw ISO 20022 camt.054.001.08 or camt.053.001.08 XML body with bounded stream cap")
    public ImportReconciliationResponse importRawXml(
            @RequestParam(defaultValue = "statement.xml") String fileName,
            HttpServletRequest request
    ) throws IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength > maxPayloadBytes) {
            throw new Iso20022ParsingException(
                    "ISO 20022 XML payload (%d bytes) exceeds maximum allowed limit (%d bytes)"
                            .formatted(contentLength, maxPayloadBytes));
        }
        byte[] xmlPayload = readBounded(request.getInputStream());
        ImportReconciliationResult result = reconciliationService.importAndReconcile(fileName, xmlPayload);
        return toResponse(result);
    }

    @GetMapping("/batches")
    @Operation(summary = "List imported ISO 20022 batches")
    public List<ImportBatchResponse> listBatches() {
        return reconciliationService.listBatches().stream()
                .map(ImportBatchResponse::fromDomain)
                .toList();
    }

    @GetMapping("/batches/{batchId}")
    @Operation(summary = "Get reconciliation batch details and per-transaction outcomes")
    public ImportReconciliationResponse getBatch(@PathVariable UUID batchId) {
        return toResponse(reconciliationService.getBatchDetails(batchId));
    }

    @GetMapping("/manual-review")
    @Operation(summary = "List unresolved unmatched receipts and flagged reversals with ranked invoice match suggestions")
    public List<ManualReviewItemResponse> listManualReviewQueue() {
        return manualResolutionService.listPendingManualReviews().stream()
                .map(ManualReviewItemResponse::fromDomain)
                .toList();
    }

    @PostMapping("/manual-review/{recordId}/allocate")
    @Operation(summary = "Manually allocate a suspense receipt to a target invoice")
    public ReconciliationRecordResponse allocateSuspense(
            @PathVariable UUID recordId,
            @RequestHeader(value = "X-Actor", required = false) String actor,
            @Valid @RequestBody ManualAllocationRequest request
    ) {
        ReconciliationRecord resolved = manualResolutionService.allocateSuspenseToInvoice(
                recordId, request.invoiceId(), request.resolutionNote(), actor);
        return ReconciliationRecordResponse.fromDomain(resolved);
    }

    @PostMapping("/manual-review/{recordId}/acknowledge")
    @Operation(summary = "Acknowledge and close a non-suspense review item such as a bank reversal")
    public ReconciliationRecordResponse acknowledgeReview(
            @PathVariable UUID recordId,
            @RequestHeader(value = "X-Actor", required = false) String actor,
            @Valid @RequestBody(required = false) AcknowledgeReviewRequest request
    ) {
        String note = request != null ? request.resolutionNote() : null;
        ReconciliationRecord acknowledged = manualResolutionService.acknowledgeReviewItem(recordId, note, actor);
        return ReconciliationRecordResponse.fromDomain(acknowledged);
    }

    private byte[] readBounded(InputStream input) throws IOException {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxPayloadBytes) {
                    throw new Iso20022ParsingException(
                            "ISO 20022 XML payload exceeds maximum allowed limit (%d bytes)"
                                    .formatted(maxPayloadBytes));
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private ImportReconciliationResponse toResponse(ImportReconciliationResult result) {
        return new ImportReconciliationResponse(
                ImportBatchResponse.fromDomain(result.batch()),
                result.idempotentReplay(),
                result.records().stream().map(ReconciliationRecordResponse::fromDomain).toList()
        );
    }
}
