# ADR-002: Dual-Layer Idempotency and Optimistic Locking for ISO 20022 Ingestion

- **Status**: Accepted
- **Date**: 2026-12-03

## Context

Swiss banks deliver intraday credit notifications (`camt.054.001.08`) and end-of-day statements (`camt.053.001.08`) that frequently overlap for the same underlying settlement. Additionally, multiple partial payments or concurrent manual allocations can target the same invoice or suspense record.

## Decision

1. **Batch-level idempotency**: Every uploaded XML payload is fingerprinted by `SHA-256` (`import_batches`). Completed batches replay deterministically (`idempotentReplay: true`); failed batches can be retried safely without losing remaining transactions.
2. **Transaction-level idempotency**: Each bank movement is guarded by a unique constraint `(account_iban, idempotency_key)` on `bank_transactions`. A settlement seen in `camt.054` and repeated in `camt.053` is skipped as a duplicate, while distinct transactions inside a grouped `<Ntry>` remain isolated.
3. **Per-transaction `REQUIRES_NEW` + `@Version` retry**: `ReconciliationTransactionProcessor` runs each transaction in an independent transaction boundary, with bounded `@Version` optimistic-lock retries and jitter in `ReconciliationApplicationService` for concurrent partial payments. Concurrent manual allocations on `reconciliation_records` allow only one winner (`200` vs `409`).

## Consequences

- **Positive**: Safe against file re-uploads, intraday/EOD statement overlap, and multi-threaded race conditions without coarse table locks.
- **Trade-off**: High contention on a single invoice may trigger bounded retries, observable via the `reconciler.optimistic_lock.retries` Micrometer counter.
