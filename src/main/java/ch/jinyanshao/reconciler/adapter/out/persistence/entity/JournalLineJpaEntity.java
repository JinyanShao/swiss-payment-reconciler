package ch.jinyanshao.reconciler.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "journal_lines")
public class JournalLineJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "journal_entry_id", nullable = false, updatable = false)
    private JournalEntryJpaEntity journalEntry;

    @Column(name = "account_code", nullable = false, length = 16, updatable = false)
    private String accountCode;

    @Column(name = "entry_side", nullable = false, length = 6, updatable = false)
    private String entrySide;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4, updatable = false)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(name = "memo", length = 280, updatable = false)
    private String memo;

    protected JournalLineJpaEntity() {
    }

    public JournalLineJpaEntity(
            UUID id,
            String accountCode,
            String entrySide,
            BigDecimal amount,
            String currency,
            String memo
    ) {
        this.id = id;
        this.accountCode = accountCode;
        this.entrySide = entrySide;
        this.amount = amount;
        this.currency = currency;
        this.memo = memo;
    }

    void attachTo(JournalEntryJpaEntity entry) {
        this.journalEntry = entry;
    }

    public UUID getId() { return id; }
    public JournalEntryJpaEntity getJournalEntry() { return journalEntry; }
    public String getAccountCode() { return accountCode; }
    public String getEntrySide() { return entrySide; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getMemo() { return memo; }
}
