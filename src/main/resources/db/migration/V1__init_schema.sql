-- Swiss Payment Reconciler initial PostgreSQL schema
-- Aligned with SIX Swiss Payment Standards (SPS 2025/2026) and Swiss KMU Chart of Accounts

CREATE TABLE ledger_accounts (
    code          VARCHAR(16)  PRIMARY KEY,
    name          VARCHAR(120) NOT NULL,
    account_type  VARCHAR(24)  NOT NULL CHECK (account_type IN ('ASSET', 'LIABILITY', 'REVENUE', 'EXPENSE')),
    normal_side   VARCHAR(6)   NOT NULL CHECK (normal_side IN ('DEBIT', 'CREDIT'))
);

INSERT INTO ledger_accounts (code, name, account_type, normal_side) VALUES
    ('1020', 'Bank Account (CHF/EUR Clearing)',        'ASSET',     'DEBIT'),
    ('1090', 'Unallocated Receipts Suspense',          'LIABILITY', 'CREDIT'),
    ('1100', 'Accounts Receivable (Trade Debtors)',    'ASSET',     'DEBIT'),
    ('2050', 'Customer Overpayment Liability',         'LIABILITY', 'CREDIT'),
    ('3000', 'Operating Revenue',                      'REVENUE',   'CREDIT'),
    ('6940', 'Bank Charges and Settlement Fees',       'EXPENSE',   'DEBIT');

CREATE TABLE invoices (
    id                      UUID           PRIMARY KEY,
    invoice_number          VARCHAR(64)    NOT NULL UNIQUE,
    creditor_iban           VARCHAR(34)    NOT NULL,
    creditor_name           VARCHAR(70)    NOT NULL,
    creditor_street         VARCHAR(70)    NOT NULL,
    creditor_house_number   VARCHAR(16)    NOT NULL,
    creditor_postal_code    VARCHAR(16)    NOT NULL,
    creditor_town           VARCHAR(35)    NOT NULL,
    creditor_country        VARCHAR(2)     NOT NULL,
    debtor_name             VARCHAR(70)    NOT NULL,
    debtor_street           VARCHAR(70)    NOT NULL,
    debtor_house_number     VARCHAR(16)    NOT NULL,
    debtor_postal_code      VARCHAR(16)    NOT NULL,
    debtor_town             VARCHAR(35)    NOT NULL,
    debtor_country          VARCHAR(2)     NOT NULL,
    reference_type          VARCHAR(12)    NOT NULL CHECK (reference_type IN ('QRR', 'SCOR')),
    normalized_reference    VARCHAR(35)    NOT NULL,
    currency                VARCHAR(3)     NOT NULL CHECK (currency IN ('CHF', 'EUR')),
    total_amount            NUMERIC(19, 4) NOT NULL CHECK (total_amount > 0),
    paid_amount             NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (paid_amount >= 0),
    overpaid_amount         NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (overpaid_amount >= 0),
    status                  VARCHAR(24)    NOT NULL CHECK (status IN ('OPEN', 'PARTIALLY_PAID', 'PAID', 'OVERPAID', 'CANCELLED')),
    issue_date              DATE           NOT NULL,
    due_date                DATE           NOT NULL,
    additional_info         VARCHAR(140),
    created_at              TIMESTAMPTZ    NOT NULL,
    updated_at              TIMESTAMPTZ    NOT NULL,
    version                 BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT uq_invoices_reference UNIQUE (reference_type, normalized_reference),
    CONSTRAINT chk_invoices_due_after_issue CHECK (due_date >= issue_date)
);

CREATE INDEX idx_invoices_status ON invoices (status);
CREATE INDEX idx_invoices_normalized_ref ON invoices (normalized_reference);

CREATE TABLE import_batches (
    id                  UUID         PRIMARY KEY,
    file_name           VARCHAR(255) NOT NULL,
    file_sha256         VARCHAR(64)  NOT NULL UNIQUE CHECK (char_length(file_sha256) = 64),
    status              VARCHAR(24)  NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'FAILED')),
    message_type        VARCHAR(32)  NOT NULL CHECK (message_type IN ('CAMT_054_001_08', 'CAMT_053_001_08')),
    message_id          VARCHAR(70)  NOT NULL,
    account_iban        VARCHAR(34)  NOT NULL,
    creation_timestamp  TIMESTAMPTZ,
    total_entries       INT          NOT NULL DEFAULT 0 CHECK (total_entries >= 0),
    processed_entries   INT          NOT NULL DEFAULT 0 CHECK (processed_entries >= 0),
    duplicate_entries   INT          NOT NULL DEFAULT 0 CHECK (duplicate_entries >= 0),
    imported_at         TIMESTAMPTZ  NOT NULL
);

CREATE TABLE bank_transactions (
    id                        UUID           PRIMARY KEY,
    batch_id                  UUID           NOT NULL REFERENCES import_batches (id),
    account_iban              VARCHAR(34)    NOT NULL,
    idempotency_key           VARCHAR(128)   NOT NULL,
    message_type              VARCHAR(32)    NOT NULL,
    bank_tx_reference         VARCHAR(128),
    end_to_end_id             VARCHAR(70),
    credit_debit_indicator    VARCHAR(8)     NOT NULL CHECK (credit_debit_indicator IN ('CRDT', 'DBIT')),
    reversal                  BOOLEAN        NOT NULL DEFAULT FALSE,
    booking_date              DATE           NOT NULL,
    value_date                DATE           NOT NULL,
    currency                  VARCHAR(3)     NOT NULL CHECK (currency IN ('CHF', 'EUR')),
    amount                    NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    reference_type            VARCHAR(12),
    raw_reference             VARCHAR(70),
    normalized_reference      VARCHAR(35),
    debtor_name               VARCHAR(140),
    debtor_iban               VARCHAR(34),
    remittance_unstructured   VARCHAR(280),
    imported_at               TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_bank_tx_account_idempotency UNIQUE (account_iban, idempotency_key)
);

CREATE INDEX idx_bank_tx_batch_id ON bank_transactions (batch_id);
CREATE INDEX idx_bank_tx_norm_ref ON bank_transactions (normalized_reference);

CREATE TABLE journal_entries (
    id                     UUID         PRIMARY KEY,
    entry_number           BIGSERIAL    NOT NULL UNIQUE,
    entry_type             VARCHAR(32)  NOT NULL CHECK (entry_type IN (
                               'INVOICE_ISSUED',
                               'PAYMENT_SETTLEMENT',
                               'PAYMENT_OVERPAYMENT',
                               'SUSPENSE_RECEIPT',
                               'MANUAL_ALLOCATION',
                               'BANK_CHARGE',
                               'REVERSAL'
                           )),
    reference_id           VARCHAR(128) NOT NULL,
    description            VARCHAR(280) NOT NULL,
    posting_date           DATE         NOT NULL,
    currency               VARCHAR(3)   NOT NULL CHECK (currency IN ('CHF', 'EUR')),
    reversal_of_entry_id   UUID         REFERENCES journal_entries (id),
    created_at             TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_journal_entries_ref ON journal_entries (reference_id);
CREATE INDEX idx_journal_entries_posting_date ON journal_entries (posting_date);
CREATE UNIQUE INDEX uq_journal_reversal_target
    ON journal_entries (reversal_of_entry_id)
    WHERE reversal_of_entry_id IS NOT NULL;

CREATE TABLE journal_lines (
    id                UUID           PRIMARY KEY,
    journal_entry_id  UUID           NOT NULL REFERENCES journal_entries (id),
    account_code      VARCHAR(16)    NOT NULL REFERENCES ledger_accounts (code),
    entry_side        VARCHAR(6)     NOT NULL CHECK (entry_side IN ('DEBIT', 'CREDIT')),
    amount            NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    currency          VARCHAR(3)     NOT NULL CHECK (currency IN ('CHF', 'EUR')),
    memo              VARCHAR(280)
);

CREATE INDEX idx_journal_lines_entry ON journal_lines (journal_entry_id);
CREATE INDEX idx_journal_lines_account ON journal_lines (account_code);

CREATE TABLE reconciliation_records (
    id                     UUID           PRIMARY KEY,
    bank_transaction_id    UUID           NOT NULL UNIQUE REFERENCES bank_transactions (id),
    invoice_id             UUID           REFERENCES invoices (id),
    journal_entry_id       UUID           REFERENCES journal_entries (id),
    outcome                VARCHAR(40)    NOT NULL CHECK (outcome IN (
                               'MATCHED_EXACT',
                               'PARTIAL_PAYMENT',
                               'OVERPAYMENT',
                               'UNMATCHED_NO_REFERENCE',
                               'UNMATCHED_INVALID_REFERENCE',
                               'UNMATCHED_UNKNOWN_REFERENCE',
                               'UNMATCHED_CURRENCY_MISMATCH',
                               'UNMATCHED_INVOICE_NOT_PAYABLE',
                               'IGNORED_NON_CREDIT',
                               'MANUALLY_RESOLVED'
                           )),
    currency               VARCHAR(3)     NOT NULL CHECK (currency IN ('CHF', 'EUR')),
    applied_amount         NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (applied_amount >= 0),
    overpayment_amount     NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (overpayment_amount >= 0),
    suspense_amount        NUMERIC(19, 4) NOT NULL DEFAULT 0 CHECK (suspense_amount >= 0),
    requires_manual_review BOOLEAN        NOT NULL DEFAULT FALSE,
    resolved               BOOLEAN        NOT NULL DEFAULT TRUE,
    resolution_note        VARCHAR(280),
    created_at             TIMESTAMPTZ    NOT NULL,
    resolved_at            TIMESTAMPTZ,
    version                BIGINT         NOT NULL DEFAULT 0
);

CREATE INDEX idx_recon_invoice_id ON reconciliation_records (invoice_id);
CREATE INDEX idx_recon_manual_queue ON reconciliation_records (requires_manual_review, resolved);

-- Database-level immutability guard for double-entry ledger (append-only)
CREATE OR REPLACE FUNCTION prevent_ledger_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Ledger tables are strictly append-only; post a reversal entry instead of modifying or deleting records';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_journal_entries_immutable
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_mutation();

CREATE TRIGGER trg_journal_lines_immutable
    BEFORE UPDATE OR DELETE ON journal_lines
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_mutation();
