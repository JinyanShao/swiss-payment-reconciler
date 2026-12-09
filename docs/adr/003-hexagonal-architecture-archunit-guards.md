# ADR-003: Hexagonal Architecture and Zero-Float Financial Guardrails via ArchUnit

- **Status**: Accepted
- **Date**: 2026-12-03

## Context

Financial calculation rules (QR-IBAN vs. standard IBAN compatibility, QRR Mod-10 / SCOR Mod-97 checksums, double-entry postings, and smart matching scores) must remain deterministic, easy to unit test in milliseconds, and free from IEEE-754 floating-point rounding errors.

## Decision

1. **Framework-free domain**: The `domain` package has zero dependencies on Spring, JPA, Jackson, Prowide ISO 20022, or Codecrete QR-Bill. Pure domain services (`ReconciliationEngine`, `InvoiceMatchingAdvisor`) are wired in `application.config.DomainBeansConfig`.
2. **Zero `float`/`double` in domain and persistence**: Monetary values use `Money` (`BigDecimal` with `NUMERIC(19, 4)` in PostgreSQL), and matching confidence scores use `int` (`0–100`).
3. **Automated enforcement**: `HexagonalArchitectureTest` runs ArchUnit rules on every build (`./mvnw verify`) to forbid framework imports in `domain`, block `adapter.in` from bypassing `application`, ban `float`/`double` fields in `domain` and `adapter.out.persistence`, and prevent top-level package cycles.

## Consequences

- **Positive**: Domain tests execute in milliseconds without a Spring context or database, while architectural boundaries cannot silently erode over time.
- **Trade-off**: Adapters must explicitly map between domain records and JPA/XML/PDF representations.
