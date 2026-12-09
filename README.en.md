# Swiss Payment Reconciler

[🇫🇷 Français](README.md) | **🇬🇧 English**

[![CI](https://github.com/JinyanShao/swiss-payment-reconciler/actions/workflows/ci.yml/badge.svg)](https://github.com/JinyanShao/swiss-payment-reconciler/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21%20LTS-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.3-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![ISO 20022](https://img.shields.io/badge/ISO%2020022-camt.054%20%2F%20camt.053%20v08-1F2937)](#iso-20022-and-swiss-payment-standards)
[![JaCoCo](https://img.shields.io/badge/Line%20Coverage-89.3%25-16A34A)](#quality-and-test-coverage)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A Java 21 / Spring Boot 4 backend service covering the end-to-end Swiss accounts-receivable and bank reconciliation lifecycle: SIX-compliant QR-Bill generation, ISO 20022 intraday (`camt.054.001.08`) and end-of-day (`camt.053.001.08`) ingestion, deterministic receivable matching with smart manual-review suggestions, and an append-only double-entry general ledger modeled on the Swiss SME chart of accounts (Kontenrahmen KMU).

## Live Demo

The sequence below shows the end-to-end flow running against PostgreSQL: creating a QR invoice (`CHF 1 250.00`), generating the official PDF payment slip, automatically settling a `camt.054.001.08` credit notification, blocking a duplicate upload idempotently (`idempotentReplay: true`), and verifying a balanced trial balance.

![End-to-end demo: QR-Bill, camt.054 import, SHA-256 idempotency, and double-entry ledger](docs/media/demo-reconciliation.gif)

> HD Video (MP4, 1200×676): [docs/media/demo-reconciliation.mp4](docs/media/demo-reconciliation.mp4)

## Architecture & Engineering Decisions

For deeper rationale behind the core design choices, see the Architecture Decision Records:
- [ADR-001: Append-Only Double-Entry Ledger & PostgreSQL Triggers](docs/adr/001-immutable-double-entry-ledger.md)
- [ADR-002: Dual-Layer Idempotency & Optimistic Locking](docs/adr/002-dual-layer-idempotency-and-optimistic-locking.md)
- [ADR-003: Hexagonal Architecture & Zero-Float Guardrails](docs/adr/003-hexagonal-architecture-archunit-guards.md)

### 1. Hexagonal Domain Enforced by ArchUnit

The `domain` package has zero framework dependencies (no Spring, JPA, Jackson, or XML parser imports), enforced by [HexagonalArchitectureTest](src/test/java/ch/jinyanshao/reconciler/architecture/HexagonalArchitectureTest.java). ArchUnit rules also ban `float` and `double` fields across `domain` and `adapter.out.persistence` so all monetary values stay in `BigDecimal` (`NUMERIC(19, 4)` in PostgreSQL).

```mermaid
flowchart LR
    Client["REST Clients / Bank Feed"] --> Web["adapter.in.web<br/>Controllers + RFC 9457 + OpenAPI"]
    Web --> App["application.service<br/>Idempotent Import, @Version Retry, Audit & Metrics"]
    App --> Domain["domain<br/>Pure Java 21 Core<br/>Money, SwissIban, QRR/SCOR, Engine, Advisor, Ledger"]
    App --> OutPorts["application.port.out"]
    OutPorts --> Jpa["adapter.out.persistence<br/>JPA + Flyway + PG Triggers"]
    OutPorts --> Iso["adapter.out.iso20022<br/>XXE Guard + Prowide camt.054/053"]
    OutPorts --> Qr["adapter.out.qrbill<br/>Codecrete QR-Bill PDF/SVG"]
    Jpa --> Pg[("PostgreSQL 16")]
```

### 2. ISO 20022 and Swiss Payment Standards

- **SIX SPS 2025/2026 Compliance**: Validates CH/LI IBANs via ISO 13616 Modulo 97 (`02..98`), distinguishes QR-IBANs (`30000–31999`), enforces 27-digit QRR (recursive Mod-10) with QR-IBAN and ISO 11649 SCOR (`RFxx`) with standard IBAN, plus structured postal addresses.
- **QR-Bill Generation**: Produces official PDF and SVG payment slips in `DE`, `FR`, `IT`, and `EN` (`CHF` / `EUR`) via `net.codecrete.qrbill:qrbill-generator`.
- **Hardened XML Ingestion**: Caps payloads at 5 MB and runs a pre-parse DOM guard blocking `DOCTYPE` / external entities (XXE and *Billion Laughs* protection), preserving declared encoding (`ISO-8859-1` included), ignoring non-booked entries (`PDNG` / `INFO`), and rejecting legacy `.04` schemas with RFC 9457 `ProblemDetail`.

![Swiss QR-Bill sample generated in French with QRR and QR-IBAN](docs/media/qrbill-fr-sample.png)

### 3. Dual-Layer Idempotency, Concurrency & Smart Manual Review

- **Batch-level**: `SHA-256` payload fingerprinting (`IN_PROGRESS -> COMPLETED | FAILED`) replays completed uploads idempotently and allows safe recovery of failed batches.
- **Transaction-level**: Unique `(account_iban, idempotency_key)` prevents double-posting when a credit appears in `camt.054` intraday and again in `camt.053` end-of-day.
- **Optimistic locking**: `@Version` on `invoices` and `reconciliation_records` with `REQUIRES_NEW` per-transaction boundaries and bounded jittered retries; concurrent manual allocations allow only one winner (`200` vs `409`).
- **Smart matching suggestions**: `InvoiceMatchingAdvisor` scores open/partially-paid invoices (`0–100`) by exact/partial amount, normalized debtor name overlap, invoice number hints in remittance text, and payment window proximity.

### 4. Immutable Double-Entry Ledger, Audit & Observability

- Every `JournalEntry` enforces `SUM(DEBIT) == SUM(CREDIT)`, backed by PostgreSQL `BEFORE UPDATE OR DELETE` triggers and a partial unique index preventing duplicate reversals.
- Manual resolutions (`allocate`, `acknowledge`) and ledger reversals (`reverse`) record `resolved_by` / `created_by` from the `X-Actor` header.
- Business metrics (`reconciler.manual_review.pending` gauge, `reconciler.manual_review.resolved`, `reconciler.ledger.reversals`, `reconciler.transactions.processed`, `reconciler.imports.replay`) are exposed at `/actuator/metrics` and `/actuator/prometheus`.

## Running Locally

### Prerequisites

- Docker (for PostgreSQL and Testcontainers)
- Java 21+ (Maven wrapper `./mvnw` included)

### Run the Full Verification Suite

Runs unit tests, ArchUnit rules, Flyway migrations against a real PostgreSQL 16 container (Testcontainers), concurrency integration tests, and JaCoCo coverage thresholds (≥ 85%):

```bash
./mvnw verify
```

![JaCoCo package coverage report](docs/media/jacoco-coverage.png)

### Start the API with PostgreSQL

```bash
docker compose up -d postgres
./mvnw spring-boot:run
```

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI spec: `http://localhost:8080/v3/api-docs`
- Health & metrics: `http://localhost:8080/actuator/health`, `http://localhost:8080/actuator/metrics`, `http://localhost:8080/actuator/prometheus`

### Run the End-to-End Demo Script

```bash
./scripts/demo.sh
```

## REST API Overview

![Interactive OpenAPI 3.1 documentation in Swagger UI](docs/media/swagger-ui.png)

| Method | Endpoint | Purpose |
| :--- | :--- | :--- |
| `POST` | `/api/v1/invoices` | Issue a Swiss invoice (QRR or SCOR) and post `Dt 1100 / Ct 3000` |
| `GET` | `/api/v1/invoices` | List invoices (`?status=OPEN\|PARTIALLY_PAID\|PAID\|OVERPAID\|CANCELLED`) |
| `GET` | `/api/v1/invoices/{id}` | Get invoice amounts, status, and `@Version` |
| `POST` | `/api/v1/invoices/{id}/cancel` | Cancel an `OPEN` invoice with an offsetting reversal entry |
| `GET` | `/api/v1/invoices/{id}/qrbill` | Generate SIX QR-Bill (`?format=PDF\|SVG&language=DE\|FR\|IT\|EN`) |
| `POST` | `/api/v1/reconciliation/import` | Import `camt.054.001.08` or `camt.053.001.08` (`multipart/form-data`) |
| `POST` | `/api/v1/reconciliation/import/xml` | Submit raw ISO 20022 XML (`application/xml`) |
| `GET` | `/api/v1/reconciliation/batches` | List imported batches and duplicate counters |
| `GET` | `/api/v1/reconciliation/manual-review` | List unresolved suspense items and ranked invoice match suggestions |
| `POST` | `/api/v1/reconciliation/manual-review/{recordId}/allocate` | Allocate suspense receipt to an open invoice (supports `X-Actor` audit header) |
| `POST` | `/api/v1/reconciliation/manual-review/{recordId}/acknowledge` | Acknowledge a non-suspense review item (supports `X-Actor` audit header) |
| `GET` | `/api/v1/ledger/entries` | List immutable general ledger entries |
| `POST` | `/api/v1/ledger/entries/{entryId}/reverse` | Post an opposite-side reversal entry (supports `X-Actor` audit header) |
| `GET` | `/api/v1/ledger/trial-balance` | Compute real-time Swiss KMU trial balance (`?currency=CHF\|EUR`) |

## License

MIT — see [LICENSE](LICENSE).
