# ADR-001: Append-Only Double-Entry Ledger Enforced by Domain Invariants and PostgreSQL Triggers

- **Status**: Accepted
- **Date**: 2026-12-03

## Context

In Swiss SME accounting (Kontenrahmen KMU), financial auditability requires that once a journal entry is posted, it must never be silently edited or deleted—even by bugs or direct SQL maintenance.

## Decision

1. **Domain-level balance invariant**: `JournalEntry` validates at construction time that it contains at least two `JournalLine` items, shares a single currency (`CHF` or `EUR`), uses strictly positive line amounts (`Money`), and satisfies `SUM(DEBIT) == SUM(CREDIT)`.
2. **Append-only reversals & sub-ledger consistency**: Corrections are modeled as new `REVERSAL` entries linked via `reversal_of_entry_id`, with a partial unique index (`uq_journal_reversal_target`) preventing double reversals of the same entry. To prevent sub-ledger vs. general-ledger desynchronization, raw GL reversal (`POST /api/v1/ledger/entries/{id}/reverse`) is restricted to standalone GL entries (`BANK_CHARGE`). `INVOICE_ISSUED` entries must be reversed atomically via `POST /api/v1/invoices/{id}/cancel`, and payment/suspense entries (`PAYMENT_SETTLEMENT`, `PAYMENT_OVERPAYMENT`, `SUSPENSE_RECEIPT`, `MANUAL_ALLOCATION`) cannot be reversed in isolation without a dedicated payment-unallocation workflow.
3. **Database-level immutability**: PostgreSQL `BEFORE UPDATE OR DELETE` triggers block any mutation on `journal_entries` and `journal_lines`.
4. **Audit trail**: `created_by` (populated from `X-Actor` or `"system"`) records who triggered each posting.

## Consequences

- **Positive**: Strong defense-in-depth—neither application bugs nor accidental JPA dirty-checking can alter historical ledger postings.
- **Trade-off**: Schema migrations affecting `journal_entries` must use additive DDL (e.g., `ALTER TABLE ... ADD COLUMN ... DEFAULT`) rather than row updates.
