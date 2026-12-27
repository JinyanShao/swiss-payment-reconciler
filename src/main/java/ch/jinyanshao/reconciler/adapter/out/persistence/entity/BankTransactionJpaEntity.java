package ch.jinyanshao.reconciler.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "bank_transactions")
public class BankTransactionJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "batch_id", nullable = false, updatable = false)
    private UUID batchId;

    @Column(name = "account_iban", nullable = false, length = 34)
    private String accountIban;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "message_type", nullable = false, length = 32)
    private String messageType;

    @Column(name = "bank_tx_reference", length = 128)
    private String bankTxReference;

    @Column(name = "end_to_end_id", length = 70)
    private String endToEndId;

    @Column(name = "credit_debit_indicator", nullable = false, length = 8)
    private String creditDebitIndicator;

    @Column(name = "reversal", nullable = false)
    private boolean reversal;

    @Column(name = "booking_date", nullable = false)
    private LocalDate bookingDate;

    @Column(name = "value_date", nullable = false)
    private LocalDate valueDate;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "reference_type", length = 12)
    private String referenceType;

    @Column(name = "raw_reference", length = 70)
    private String rawReference;

    @Column(name = "normalized_reference", length = 35)
    private String normalizedReference;

    @Column(name = "debtor_name", length = 140)
    private String debtorName;

    @Column(name = "debtor_iban", length = 34)
    private String debtorIban;

    @Column(name = "remittance_unstructured", length = 280)
    private String remittanceUnstructured;

    @Column(name = "bank_tx_code", length = 32)
    private String bankTxCode;

    @Column(name = "imported_at", nullable = false, updatable = false)
    private Instant importedAt;

    protected BankTransactionJpaEntity() {
    }

    public BankTransactionJpaEntity(
            UUID id,
            UUID batchId,
            String accountIban,
            String idempotencyKey,
            String messageType,
            String bankTxReference,
            String endToEndId,
            String creditDebitIndicator,
            boolean reversal,
            LocalDate bookingDate,
            LocalDate valueDate,
            String currency,
            BigDecimal amount,
            String referenceType,
            String rawReference,
            String normalizedReference,
            String debtorName,
            String debtorIban,
            String remittanceUnstructured,
            String bankTxCode,
            Instant importedAt
    ) {
        this.id = id;
        this.batchId = batchId;
        this.accountIban = accountIban;
        this.idempotencyKey = idempotencyKey;
        this.messageType = messageType;
        this.bankTxReference = bankTxReference;
        this.endToEndId = endToEndId;
        this.creditDebitIndicator = creditDebitIndicator;
        this.reversal = reversal;
        this.bookingDate = bookingDate;
        this.valueDate = valueDate;
        this.currency = currency;
        this.amount = amount;
        this.referenceType = referenceType;
        this.rawReference = rawReference;
        this.normalizedReference = normalizedReference;
        this.debtorName = debtorName;
        this.debtorIban = debtorIban;
        this.remittanceUnstructured = remittanceUnstructured;
        this.bankTxCode = bankTxCode;
        this.importedAt = importedAt;
    }

    public UUID getId() { return id; }
    public UUID getBatchId() { return batchId; }
    public String getAccountIban() { return accountIban; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getMessageType() { return messageType; }
    public String getBankTxReference() { return bankTxReference; }
    public String getEndToEndId() { return endToEndId; }
    public String getCreditDebitIndicator() { return creditDebitIndicator; }
    public boolean isReversal() { return reversal; }
    public LocalDate getBookingDate() { return bookingDate; }
    public LocalDate getValueDate() { return valueDate; }
    public String getCurrency() { return currency; }
    public BigDecimal getAmount() { return amount; }
    public String getReferenceType() { return referenceType; }
    public String getRawReference() { return rawReference; }
    public String getNormalizedReference() { return normalizedReference; }
    public String getDebtorName() { return debtorName; }
    public String getDebtorIban() { return debtorIban; }
    public String getRemittanceUnstructured() { return remittanceUnstructured; }
    public String getBankTxCode() { return bankTxCode; }
    public Instant getImportedAt() { return importedAt; }
}
