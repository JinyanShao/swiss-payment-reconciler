# Swiss Payment Reconciler

[🇫🇷 Français](README.md) | **🇬🇧 English**

[![CI](https://github.com/JinyanShao/swiss-payment-reconciler/actions/workflows/ci.yml/badge.svg)](https://github.com/JinyanShao/swiss-payment-reconciler/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21%20LTS-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.3-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![ISO 20022](https://img.shields.io/badge/ISO%2020022-camt.054%20%2F%20camt.053%20v08-1F2937)](#iso-20022-and-swiss-payment-standards)
[![JaCoCo](https://img.shields.io/badge/Line%20Coverage-89.6%25-16A34A)](#quality-and-test-coverage)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A scoped Java 21 / Spring Boot 4 backend prototype for Swiss accounts-receivable (AR) reconciliation: QR-Bill generation (via `qrbill-generator`), ISO 20022 intraday (`camt.054.001.08`) and end-of-day (`camt.053.001.08`) ingestion, deterministic receivable matching with manual-review suggestions, and a 6-account append-only double-entry ledger modeled on the Swiss SME chart of accounts (Kontenrahmen KMU).

## Live Demo

The walkthrough below demonstrates the interactive workbench connected to PostgreSQL: seeding a Swiss SME dataset, inspecting live SIX QR-Bill SVGs, resolving `1090` suspense items, replaying `camt.054 → camt.053` duplicates, running a 2-thread `@Version` race (`200` vs `409`), blocking an XXE attack (`422`), and verifying a balanced trial balance.

![Interactive Swiss Reconciler Workbench and ISO 20022 Chaos Sandbox](docs/media/demo-reconciliation.gif)

> HD Video (MP4, 1280×720): [docs/media/demo-reconciliation.mp4](docs/media/demo-reconciliation.mp4)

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

### 2. Supported ISO 20022 Formats and Swiss Payment Rules

- **Implemented SIX SPS Rules (Scoped Subset)**:
  - Supported XML schemas: **`camt.054.001.08`** and **`camt.053.001.08`** only; legacy `.04` schemas and unsupported namespaces are rejected with HTTP `422` (`ProblemDetail`).
  - Supported currencies: **`CHF`** and **`EUR`**.
  - IBAN & references: validates CH/LI IBANs via ISO 13616 Modulo 97 (`02..98`), distinguishes QR-IBANs (`30000–31999`), enforces 27-digit QRR (recursive Mod-10) with QR-IBAN and ISO 11649 SCOR (`RFxx`) with standard IBAN, plus structured postal addresses.
- **QR-Bill Generation**: Produces PDF and SVG payment slips in `DE`, `FR`, `IT`, and `EN` (`CHF` / `EUR`) via `net.codecrete.qrbill:qrbill-generator`.
- **Hardened XML Ingestion & Batch Amount Validation**: Caps payloads at 5 MB, runs a pre-parse DOM guard blocking `DOCTYPE` / external entities (XXE and *Billion Laughs* protection), preserves declared encoding (`ISO-8859-1` included), ignores non-booked entries (`PDNG` / `INFO`), requires explicit `<TxDtls>/<Amt>` on every transaction inside multi-transaction batch entries (refusing fallback to `<Ntry>/<Amt>`), and cross-checks `<Ntry>/<Amt>` against the net sum of `<TxDtls>/<Amt>` for same-currency entries without `<Chrgs>` or `<AmtDtls>`.
- **Explicit Debit (`DBIT`) Classification**: Only `DBIT` movements carrying an explicit structured ISO 20022 `<BkTxCd>` bank-charge code (family `CHRG` or sub-family `CHRG`/`FEES`, e.g., `ACMT/MDOP/CHRG`) are automatically posted to `6940 Bank Charges`. All other outgoing debits (e.g., supplier transfers `PMNT/ICDT/STDO`, payroll, or uncoded debits) are never silently classified as bank fees—they produce no ledger entry and route to the manual review queue (`/acknowledge`).

![Swiss QR-Bill sample generated in French with QRR and QR-IBAN](docs/media/qrbill-fr-sample.png)

### 3. Dual-Layer Idempotency, Concurrency & Smart Manual Review

- **Batch-level**: `SHA-256` payload fingerprinting (`IN_PROGRESS -> COMPLETED | FAILED`) replays completed uploads idempotently. Retrying a `FAILED` batch performs an atomic CAS claim (`UPDATE ... SET status = 'IN_PROGRESS' WHERE id = :id AND status = 'FAILED'`) after XML parsing, recomputes `processed_entries` / `duplicate_entries` deterministically, and deduplicates repeated transactions within the same file.
- **Transaction-level**: Unique `(account_iban, idempotency_key)` prevents double-posting when a credit appears in `camt.054` intraday and again in `camt.053` end-of-day.
- **Optimistic locking & metrics**: `@Version` on `invoices` and `reconciliation_records` with `REQUIRES_NEW` per-transaction boundaries and bounded jittered attempts (`optimistic-lock-max-retries: 5` total attempts by default: 1 initial + 4 retries). Micrometer tracks `reconciler.optimistic_lock.conflicts`, `.retries`, and `.exhausted` separately (`conflicts == retries + exhausted`). Manual allocations fail fast with `409 Conflict` without blind auto-retry so operators re-confirm against fresh invoice and `1090` suspense state.
- **Smart matching suggestions**: `InvoiceMatchingAdvisor` scores open/partially-paid invoices (`0–100`) by exact/partial amount, normalized debtor name overlap, invoice number hints in remittance text, and payment window proximity.

### 4. Immutable Double-Entry Ledger, Audit & Observability

- Every `JournalEntry` enforces `SUM(DEBIT) == SUM(CREDIT)`, backed by PostgreSQL `BEFORE UPDATE OR DELETE` triggers and a partial unique index preventing duplicate reversals.
- **Sub-ledger vs. GL reversal boundary**: Direct GL reversal (`POST /api/v1/ledger/entries/{entryId}/reverse`) is restricted to standalone GL entries (`BANK_CHARGE`) so raw ledger reversals cannot desynchronize invoice balances or `1090` suspense records. Open invoices are cancelled atomically via `POST /api/v1/invoices/{id}/cancel`; automated payment/allocation reversal is intentionally out of scope.
- Manual resolutions (`allocate`, `acknowledge`) and ledger reversals (`reverse`) record `resolved_by` / `created_by` from the `X-Actor` header.
- Business metrics (`reconciler.manual_review.pending` gauge, `reconciler.manual_review.resolved`, `reconciler.ledger.reversals`, `reconciler.transactions.processed`, `reconciler.imports.replay`, `reconciler.optimistic_lock.*`) are exposed via `/actuator/metrics` and `/actuator/prometheus` (backed by `micrometer-registry-prometheus`).

## Scope & Non-Goals

This repository is a **scoped backend engineering prototype** focused on accounts-receivable payment reconciliation—not a production-certified banking or ERP platform:

- **Not certified for statutory accounting or banking**: No formal SIX certification, no VAT/MWST handling, FX revaluation, fiscal period close, or Swiss OR/GeBüV statutory audit compliance.
- **Security model**: No authentication/authorization, RBAC, multi-tenancy, or encryption at rest (`X-Actor` is an unauthenticated header for audit demonstration). Destructive sandbox endpoints (`/api/v1/sandbox/seed` and `/reset`, which run `TRUNCATE ... CASCADE`) are **disabled by default** (`SANDBOX_ENABLED=false`).
- **Out-of-scope payment flows**: No Accounts Payable (supplier invoices, payroll, tax transfers), no automated payment-unallocation workflow for bank recalls (`RvslInd=true` enters manual review), and no `pain.001`, `camt.052`, or EBICS/SWIFT transport integration.

## Running Locally

### Prerequisites

- Docker (for PostgreSQL and Testcontainers)
- Java 21+ (Maven wrapper `./mvnw` included)

### Run the Full Verification Suite

Runs unit tests, ArchUnit rules, Flyway migrations against a real PostgreSQL 16 container (Testcontainers), concurrency integration tests, and JaCoCo coverage thresholds (≥ 85%):

```bash
./mvnw verify
```

### Quality and Test Coverage

In GitHub Actions CI, **54 executed tests** (57 discovered; 3 opt-in PostgreSQL 16 matrix suites gated behind `-Dpg16.lab=true` are skipped by default) pass with zero failures across ArchUnit, domain, ISO 20022 parser, QR-Bill generator, and real PostgreSQL 16 Testcontainers integration tests including deterministic barrier-based concurrency checks. JaCoCo line coverage is **89.6%** (`2,004 / 2,237` lines; branch coverage: `66.1%`), with core packages above the 85% gate (`application.service`: 88.9%, `domain.model`: 86.4%, `domain.service`: 93.3%).

![JaCoCo package coverage report](docs/media/jacoco-coverage.png)

### Start the API with PostgreSQL (Safe Default)

```bash
docker compose up -d postgres
./mvnw spring-boot:run
```

Or run the full containerized stack (`postgres:16-alpine` on port `5432` + API on port `8080`):

```bash
docker compose up --build
```

> **Sandbox safety**: By default (`SANDBOX_ENABLED=false`, including in `docker-compose.yml`), `/api/v1/sandbox/seed` and `/api/v1/sandbox/reset` are not registered (`404`). To enable the interactive **Démo Suisse** / **Reset** buttons in an isolated local demo environment, opt in explicitly:
>
> ```bash
> SANDBOX_ENABLED=true ./mvnw spring-boot:run
> ```

Once running:

- **Interactive Workbench**: `http://localhost:8080/`
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI spec: `http://localhost:8080/v3/api-docs`
- Actuator & observability (`health`, `info`, `metrics`, `prometheus`): `http://localhost:8080/actuator/health`, `http://localhost:8080/actuator/metrics`, `http://localhost:8080/actuator/prometheus` (`health.show-details` is set to `when_authorized`)

### Run the End-to-End Demo Script (No Sandbox Required)

Works against a running local instance even with `SANDBOX_ENABLED=false`:

```bash
./scripts/demo.sh
```

## Interactive Workbench & Chaos Sandbox

The application serves a built-in Swiss reconciliation workbench (`src/main/resources/static/`) at `http://localhost:8080/`:

- **Invoices & QR-Bill (Master-Detail)**: inspect receivables and render official SIX QR-Bill SVG/PDF slips (`FR` / `DE` / `IT` / `EN`) inline.
- **ISO 20022 & Concurrency Simulator**: inject live `camt.054` / `camt.053` payloads (partial payment, overpayment, duplicate replay, XXE attack `422`) and run a 2-thread `@Version` race (`200 OK` vs `409 Conflict`).
- **Ledger & Trial Balance**: real-time Swiss KMU trial balance (`DEBIT == CREDIT`) and append-only journal postings with `REVERSAL` support.

![Master-detail invoices and live QR-Bill SVG inspector](docs/media/cockpit-invoices-qrbill.png)

![ISO 20022 simulator and @Version concurrency race (200 vs 409)](docs/media/cockpit-simulator-race.png)

![Swiss KMU trial balance and immutable journal postings](docs/media/cockpit-ledger-balance.png)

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
| `POST` | `/api/v1/ledger/entries/{entryId}/reverse` | Post an opposite-side reversal for a standalone GL entry (`BANK_CHARGE`; supports `X-Actor`) |
| `GET` | `/api/v1/ledger/trial-balance` | Compute real-time Swiss KMU trial balance (`?currency=CHF\|EUR`) |
| `POST` | `/api/v1/sandbox/seed` | Reset and seed a demo dataset (only when `SANDBOX_ENABLED=true`) |
| `POST` | `/api/v1/sandbox/reset` | Clear transactional sandbox tables (only when `SANDBOX_ENABLED=true`) |

## License

MIT — see [LICENSE](LICENSE).
