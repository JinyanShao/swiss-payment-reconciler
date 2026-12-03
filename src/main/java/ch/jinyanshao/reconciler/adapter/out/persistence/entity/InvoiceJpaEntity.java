package ch.jinyanshao.reconciler.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "invoices")
public class InvoiceJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "invoice_number", nullable = false, length = 64, unique = true)
    private String invoiceNumber;

    @Column(name = "creditor_iban", nullable = false, length = 34)
    private String creditorIban;

    @Column(name = "creditor_name", nullable = false, length = 70)
    private String creditorName;

    @Column(name = "creditor_street", nullable = false, length = 70)
    private String creditorStreet;

    @Column(name = "creditor_house_number", nullable = false, length = 16)
    private String creditorHouseNumber;

    @Column(name = "creditor_postal_code", nullable = false, length = 16)
    private String creditorPostalCode;

    @Column(name = "creditor_town", nullable = false, length = 35)
    private String creditorTown;

    @Column(name = "creditor_country", nullable = false, length = 2)
    private String creditorCountry;

    @Column(name = "debtor_name", nullable = false, length = 70)
    private String debtorName;

    @Column(name = "debtor_street", nullable = false, length = 70)
    private String debtorStreet;

    @Column(name = "debtor_house_number", nullable = false, length = 16)
    private String debtorHouseNumber;

    @Column(name = "debtor_postal_code", nullable = false, length = 16)
    private String debtorPostalCode;

    @Column(name = "debtor_town", nullable = false, length = 35)
    private String debtorTown;

    @Column(name = "debtor_country", nullable = false, length = 2)
    private String debtorCountry;

    @Column(name = "reference_type", nullable = false, length = 12)
    private String referenceType;

    @Column(name = "normalized_reference", nullable = false, length = 35)
    private String normalizedReference;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "total_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal totalAmount;

    @Column(name = "paid_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal paidAmount;

    @Column(name = "overpaid_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal overpaidAmount;

    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "issue_date", nullable = false)
    private LocalDate issueDate;

    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @Column(name = "additional_info", length = 140)
    private String additionalInfo;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected InvoiceJpaEntity() {
    }

    public InvoiceJpaEntity(
            UUID id,
            String invoiceNumber,
            String creditorIban,
            String creditorName,
            String creditorStreet,
            String creditorHouseNumber,
            String creditorPostalCode,
            String creditorTown,
            String creditorCountry,
            String debtorName,
            String debtorStreet,
            String debtorHouseNumber,
            String debtorPostalCode,
            String debtorTown,
            String debtorCountry,
            String referenceType,
            String normalizedReference,
            String currency,
            BigDecimal totalAmount,
            BigDecimal paidAmount,
            BigDecimal overpaidAmount,
            String status,
            LocalDate issueDate,
            LocalDate dueDate,
            String additionalInfo,
            Instant createdAt,
            Instant updatedAt,
            Long version
    ) {
        this.id = id;
        this.invoiceNumber = invoiceNumber;
        this.creditorIban = creditorIban;
        this.creditorName = creditorName;
        this.creditorStreet = creditorStreet;
        this.creditorHouseNumber = creditorHouseNumber;
        this.creditorPostalCode = creditorPostalCode;
        this.creditorTown = creditorTown;
        this.creditorCountry = creditorCountry;
        this.debtorName = debtorName;
        this.debtorStreet = debtorStreet;
        this.debtorHouseNumber = debtorHouseNumber;
        this.debtorPostalCode = debtorPostalCode;
        this.debtorTown = debtorTown;
        this.debtorCountry = debtorCountry;
        this.referenceType = referenceType;
        this.normalizedReference = normalizedReference;
        this.currency = currency;
        this.totalAmount = totalAmount;
        this.paidAmount = paidAmount;
        this.overpaidAmount = overpaidAmount;
        this.status = status;
        this.issueDate = issueDate;
        this.dueDate = dueDate;
        this.additionalInfo = additionalInfo;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.version = version;
    }

    public UUID getId() { return id; }
    public String getInvoiceNumber() { return invoiceNumber; }
    public String getCreditorIban() { return creditorIban; }
    public String getCreditorName() { return creditorName; }
    public String getCreditorStreet() { return creditorStreet; }
    public String getCreditorHouseNumber() { return creditorHouseNumber; }
    public String getCreditorPostalCode() { return creditorPostalCode; }
    public String getCreditorTown() { return creditorTown; }
    public String getCreditorCountry() { return creditorCountry; }
    public String getDebtorName() { return debtorName; }
    public String getDebtorStreet() { return debtorStreet; }
    public String getDebtorHouseNumber() { return debtorHouseNumber; }
    public String getDebtorPostalCode() { return debtorPostalCode; }
    public String getDebtorTown() { return debtorTown; }
    public String getDebtorCountry() { return debtorCountry; }
    public String getReferenceType() { return referenceType; }
    public String getNormalizedReference() { return normalizedReference; }
    public String getCurrency() { return currency; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public BigDecimal getPaidAmount() { return paidAmount; }
    public BigDecimal getOverpaidAmount() { return overpaidAmount; }
    public String getStatus() { return status; }
    public LocalDate getIssueDate() { return issueDate; }
    public LocalDate getDueDate() { return dueDate; }
    public String getAdditionalInfo() { return additionalInfo; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
