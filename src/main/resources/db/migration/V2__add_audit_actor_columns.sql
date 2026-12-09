ALTER TABLE reconciliation_records
    ADD COLUMN resolved_by VARCHAR(120);

ALTER TABLE journal_entries
    ADD COLUMN created_by VARCHAR(120) NOT NULL DEFAULT 'system';
