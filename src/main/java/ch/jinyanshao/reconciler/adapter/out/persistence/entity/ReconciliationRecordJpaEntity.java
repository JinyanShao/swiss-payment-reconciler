package ch.jinyanshao.reconciler.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "reconciliation_records")
public class ReconciliationRecordJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "bank_transaction_id", nullable = false, unique = true)
    private UUID bankTransactionId;

    @Column(name = "invoice_id")
    private UUID invoiceId;

    @Column(name = "journal_entry_id")
    private UUID journalEntryId;

    @Column(name = "outcome", nullable = false, length = 40)
    private String outcome;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "applied_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal appliedAmount;

    @Column(name = "overpayment_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal overpaymentAmount;

    @Column(name = "suspense_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal suspenseAmount;

    @Column(name = "requires_manual_review", nullable = false)
    private boolean requiresManualReview;

    @Column(name = "resolved", nullable = false)
    private boolean resolved;

    @Column(name = "resolution_note", length = 280)
    private String resolutionNote;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by", length = 120)
    private String resolvedBy;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected ReconciliationRecordJpaEntity() {
    }

    public ReconciliationRecordJpaEntity(
            UUID id,
            UUID bankTransactionId,
            UUID invoiceId,
            UUID journalEntryId,
            String outcome,
            String currency,
            BigDecimal appliedAmount,
            BigDecimal overpaymentAmount,
            BigDecimal suspenseAmount,
            boolean requiresManualReview,
            boolean resolved,
            String resolutionNote,
            Instant createdAt,
            Instant resolvedAt,
            String resolvedBy,
            Long version
    ) {
        this.id = id;
        this.bankTransactionId = bankTransactionId;
        this.invoiceId = invoiceId;
        this.journalEntryId = journalEntryId;
        this.outcome = outcome;
        this.currency = currency;
        this.appliedAmount = appliedAmount;
        this.overpaymentAmount = overpaymentAmount;
        this.suspenseAmount = suspenseAmount;
        this.requiresManualReview = requiresManualReview;
        this.resolved = resolved;
        this.resolutionNote = resolutionNote;
        this.createdAt = createdAt;
        this.resolvedAt = resolvedAt;
        this.resolvedBy = resolvedBy;
        this.version = version;
    }

    public UUID getId() { return id; }
    public UUID getBankTransactionId() { return bankTransactionId; }
    public UUID getInvoiceId() { return invoiceId; }
    public UUID getJournalEntryId() { return journalEntryId; }
    public String getOutcome() { return outcome; }
    public String getCurrency() { return currency; }
    public BigDecimal getAppliedAmount() { return appliedAmount; }
    public BigDecimal getOverpaymentAmount() { return overpaymentAmount; }
    public BigDecimal getSuspenseAmount() { return suspenseAmount; }
    public boolean isRequiresManualReview() { return requiresManualReview; }
    public boolean isResolved() { return resolved; }
    public String getResolutionNote() { return resolutionNote; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public String getResolvedBy() { return resolvedBy; }
    public Long getVersion() { return version; }
}
