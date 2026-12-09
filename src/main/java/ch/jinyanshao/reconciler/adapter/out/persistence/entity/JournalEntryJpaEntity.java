package ch.jinyanshao.reconciler.adapter.out.persistence.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

@Entity
@Table(name = "journal_entries")
public class JournalEntryJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Generated(event = EventType.INSERT)
    @Column(name = "entry_number", insertable = false, updatable = false)
    private Long entryNumber;

    @Column(name = "entry_type", nullable = false, length = 32, updatable = false)
    private String entryType;

    @Column(name = "reference_id", nullable = false, length = 128, updatable = false)
    private String referenceId;

    @Column(name = "description", nullable = false, length = 280, updatable = false)
    private String description;

    @Column(name = "posting_date", nullable = false, updatable = false)
    private LocalDate postingDate;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(name = "reversal_of_entry_id", updatable = false)
    private UUID reversalOfEntryId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false, length = 120, updatable = false)
    private String createdBy;

    @OneToMany(mappedBy = "journalEntry", cascade = CascadeType.PERSIST, fetch = FetchType.EAGER)
    @OrderBy("accountCode ASC, entrySide ASC")
    private List<JournalLineJpaEntity> lines = new ArrayList<>();

    protected JournalEntryJpaEntity() {
    }

    public JournalEntryJpaEntity(
            UUID id,
            String entryType,
            String referenceId,
            String description,
            LocalDate postingDate,
            String currency,
            UUID reversalOfEntryId,
            Instant createdAt,
            String createdBy
    ) {
        this.id = id;
        this.entryType = entryType;
        this.referenceId = referenceId;
        this.description = description;
        this.postingDate = postingDate;
        this.currency = currency;
        this.reversalOfEntryId = reversalOfEntryId;
        this.createdAt = createdAt;
        this.createdBy = createdBy;
    }

    public void addLine(JournalLineJpaEntity line) {
        lines.add(line);
        line.attachTo(this);
    }

    public UUID getId() { return id; }
    public Long getEntryNumber() { return entryNumber; }
    public String getEntryType() { return entryType; }
    public String getReferenceId() { return referenceId; }
    public String getDescription() { return description; }
    public LocalDate getPostingDate() { return postingDate; }
    public String getCurrency() { return currency; }
    public UUID getReversalOfEntryId() { return reversalOfEntryId; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCreatedBy() { return createdBy; }
    public List<JournalLineJpaEntity> getLines() { return lines; }
}
