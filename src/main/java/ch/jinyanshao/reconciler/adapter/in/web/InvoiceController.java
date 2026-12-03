package ch.jinyanshao.reconciler.adapter.in.web;

import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.CancelInvoiceRequest;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.InvoiceResponse;
import ch.jinyanshao.reconciler.adapter.in.web.dto.ApiDtos.IssueInvoiceRequest;
import ch.jinyanshao.reconciler.application.port.in.IssueInvoiceCommand;
import ch.jinyanshao.reconciler.application.service.InvoiceApplicationService;
import ch.jinyanshao.reconciler.domain.model.Invoice;
import ch.jinyanshao.reconciler.domain.model.InvoiceStatus;
import ch.jinyanshao.reconciler.domain.model.QrBillFormat;
import ch.jinyanshao.reconciler.domain.model.QrBillLanguage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/invoices")
@Tag(name = "Invoices & Swiss QR-Bill", description = "Issue invoices, manage lifecycle, and render SIX QR-Bills")
public class InvoiceController {

    private final InvoiceApplicationService invoiceService;

    public InvoiceController(InvoiceApplicationService invoiceService) {
        this.invoiceService = invoiceService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Issue a Swiss invoice and book initial double-entry receivable posting")
    public InvoiceResponse issueInvoice(@Valid @RequestBody IssueInvoiceRequest request) {
        IssueInvoiceCommand command = new IssueInvoiceCommand(
                request.invoiceNumber(),
                request.creditorIban(),
                request.creditorAddress().toDomain(),
                request.debtorAddress().toDomain(),
                request.referenceType(),
                request.paymentReference(),
                request.currency(),
                request.totalAmount(),
                request.issueDate(),
                request.dueDate(),
                request.additionalInfo()
        );
        Invoice issued = invoiceService.issueInvoice(command);
        return InvoiceResponse.fromDomain(issued);
    }

    @GetMapping
    @Operation(summary = "List invoices with optional status filter")
    public List<InvoiceResponse> listInvoices(@RequestParam(required = false) InvoiceStatus status) {
        return invoiceService.listInvoices(status).stream()
                .map(InvoiceResponse::fromDomain)
                .toList();
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get invoice details by ID")
    public InvoiceResponse getInvoice(@PathVariable UUID id) {
        return InvoiceResponse.fromDomain(invoiceService.getInvoice(id));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel an OPEN invoice and post an immutable double-entry reversal")
    public InvoiceResponse cancelInvoice(
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) CancelInvoiceRequest request
    ) {
        String reason = request != null ? request.reason() : null;
        return InvoiceResponse.fromDomain(invoiceService.cancelInvoice(id, reason));
    }

    @GetMapping("/{id}/qrbill")
    @Operation(summary = "Render SIX Swiss QR-Bill as PDF or SVG in DE/FR/IT/EN")
    public ResponseEntity<byte[]> generateQrBill(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "PDF") QrBillFormat format,
            @RequestParam(defaultValue = "DE") QrBillLanguage language
    ) {
        byte[] content = invoiceService.generateQrBill(id, format, language);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(format.mediaType()));
        headers.setContentDisposition(ContentDisposition.inline()
                .filename("qrbill-" + id + "." + format.extension())
                .build());
        return ResponseEntity.ok().headers(headers).body(content);
    }
}
