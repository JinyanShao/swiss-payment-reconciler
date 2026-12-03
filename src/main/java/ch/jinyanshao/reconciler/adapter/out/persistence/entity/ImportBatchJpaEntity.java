package ch.jinyanshao.reconciler.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "import_batches")
public class ImportBatchJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "file_name", nullable = false, length = 255)
    private String fileName;

    @Column(name = "file_sha256", nullable = false, length = 64, unique = true)
    private String fileSha256;

    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "message_type", nullable = false, length = 32)
    private String messageType;

    @Column(name = "message_id", nullable = false, length = 70)
    private String messageId;

    @Column(name = "account_iban", nullable = false, length = 34)
    private String accountIban;

    @Column(name = "creation_timestamp")
    private Instant creationTimestamp;

    @Column(name = "total_entries", nullable = false)
    private int totalEntries;

    @Column(name = "processed_entries", nullable = false)
    private int processedEntries;

    @Column(name = "duplicate_entries", nullable = false)
    private int duplicateEntries;

    @Column(name = "imported_at", nullable = false, updatable = false)
    private Instant importedAt;

    protected ImportBatchJpaEntity() {
    }

    public ImportBatchJpaEntity(
            UUID id,
            String fileName,
            String fileSha256,
            String status,
            String messageType,
            String messageId,
            String accountIban,
            Instant creationTimestamp,
            int totalEntries,
            int processedEntries,
            int duplicateEntries,
            Instant importedAt
    ) {
        this.id = id;
        this.fileName = fileName;
        this.fileSha256 = fileSha256;
        this.status = status;
        this.messageType = messageType;
        this.messageId = messageId;
        this.accountIban = accountIban;
        this.creationTimestamp = creationTimestamp;
        this.totalEntries = totalEntries;
        this.processedEntries = processedEntries;
        this.duplicateEntries = duplicateEntries;
        this.importedAt = importedAt;
    }

    public UUID getId() { return id; }
    public String getFileName() { return fileName; }
    public String getFileSha256() { return fileSha256; }
    public String getStatus() { return status; }
    public String getMessageType() { return messageType; }
    public String getMessageId() { return messageId; }
    public String getAccountIban() { return accountIban; }
    public Instant getCreationTimestamp() { return creationTimestamp; }
    public int getTotalEntries() { return totalEntries; }
    public int getProcessedEntries() { return processedEntries; }
    public int getDuplicateEntries() { return duplicateEntries; }
    public Instant getImportedAt() { return importedAt; }
}
