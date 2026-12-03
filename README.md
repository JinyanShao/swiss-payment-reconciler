# Swiss Payment Reconciler

[![Java](https://img.shields.io/badge/Java-21%20LTS-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.3-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![ISO 20022](https://img.shields.io/badge/ISO%2020022-camt.054%20%2F%20camt.053%20v08-1F2937)](#iso-20022-and-swiss-payment-standards)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

I built this Java backend service to model the full Swiss accounts-receivable loop: issuing SIX-compliant QR-Bills, ingesting ISO 20022 bank notifications (`camt.054.001.08`) and end-of-day statements (`camt.053.001.08`), reconciling incoming payments against open invoices, and recording every movement in an append-only double-entry ledger based on the Swiss KMU Chart of Accounts.

## Why I Built This

Most payment demos stop at parsing an XML file or updating a `paid` boolean on an invoice row. In Swiss banking workflows, the tricky parts happen around the edges:

- A payment can arrive intraday in a `camt.054` batch notification and show up again at night in the `camt.053` statement.
- Customers split invoices across multiple transfers, overpay by mistake, wire money without a QR reference, or pay in the wrong currency.
- Bank statements also include debit fees (`DBIT`), reversals (`RvslInd=true`), pending entries (`PDNG`), and multiple accounts in the same file.
- Accounting entries cannot be silently overwritten or deleted once posted.

I wanted a self-contained Java 21 / Spring Boot 4 / PostgreSQL codebase where those edge cases are handled explicitly in the domain model and verified against a real database.

## Design Choices I Made

### 1. Hexagonal Core Enforced with ArchUnit

I kept the `domain` package completely free of Spring, JPA, Jackson, and XML library imports, and enforced that boundary with [HexagonalArchitectureTest](src/test/java/ch/jinyanshao/reconciler/architecture/HexagonalArchitectureTest.java). The same test suite also rejects any `float` or `double` fields in `domain` or `adapter.out.persistence` so monetary values stay strictly `BigDecimal` (`NUMERIC(19, 4)` in PostgreSQL).

```mermaid
flowchart LR
    Client["REST Clients / Bank Feed"] --> Web["adapter.in.web<br/>Controllers + RFC 9457 + OpenAPI"]
    Web --> App["application.service<br/>Idempotent Import, @Version Retry, Manual Review"]
    App --> Domain["domain<br/>Pure Java 21 Core<br/>Money, SwissIban, QRR/SCOR, Engine, Ledger"]
    App --> OutPorts["application.port.out"]
    OutPorts --> Jpa["adapter.out.persistence<br/>JPA + Flyway + PG Triggers"]
    OutPorts --> Iso["adapter.out.iso20022<br/>XXE Guard + Prowide camt.054/053"]
    OutPorts --> Qr["adapter.out.qrbill<br/>Codecrete QR-Bill PDF/SVG"]
    Jpa --> Pg[("PostgreSQL 16")]
```

### 2. ISO 20022 and Swiss Payment Standards

- **SIX SPS 2025/2026 rules**: I validate CH/LI IBANs with ISO 13616 Mod-97 (`02..98`), detect QR-IBANs via institution range `30000–31999`, require 27-digit Modulo 10 recursive QRR references for QR-IBANs and ISO 11649 `RFxx` SCOR references for regular IBANs, and enforce structured postal addresses.
- **QR-Bill output**: I integrated `net.codecrete.qrbill:qrbill-generator` to render official PDF and SVG payment slips in DE, FR, IT, and EN for CHF and EUR invoices.
- **XML ingestion and hardening**: Before passing any upload to `pw-iso20022`, I stream-cap raw XML bodies (5 MB) and run a DOM pre-flight check that disables `DOCTYPE` and external entities (blocking XXE and Billion Laughs expansion), preserves declared encodings such as `ISO-8859-1`, skips non-`BOOK` entries (`PDNG`/`INFO`), and rejects legacy `.04` schemas with RFC 9457 `ProblemDetail` responses.

### 3. Two-Layer Idempotency and Concurrency Safety

- **Batch level**: Each upload is fingerprinted with `SHA-256` and tracked through `IN_PROGRESS -> COMPLETED | FAILED`. Completed files replay idempotently without re-booking; failed runs can be safely retried without losing remaining transactions.
- **Transaction level**: Each booking carries a deterministic `(account_iban, idempotency_key)` constraint per account, so an intraday `camt.054` credit repeated in an end-of-day `camt.053` statement is detected as a duplicate, while distinct items inside a batch `<Ntry>` never collide on a shared summary reference.
- **Optimistic locking**: Both `invoices` and `reconciliation_records` carry JPA `@Version` columns. Single-transaction reconciliation runs in isolated `REQUIRES_NEW` boundaries with bounded retry + jitter so concurrent partial payments never lose updates, while concurrent manual allocations of the same suspense receipt allow exactly one winner (`200` vs `409`).

### 4. Append-Only Swiss KMU Double-Entry Ledger

Every `JournalEntry` validates at construction time that it has at least two lines, a single currency, strictly positive amounts, and `SUM(DEBIT) == SUM(CREDIT)`. At the database level, PostgreSQL `BEFORE UPDATE OR DELETE` triggers block direct mutation of `journal_entries` and `journal_lines`, and a partial unique index prevents reversing the same entry twice.

| Event | Debit | Credit |
| :--- | :--- | :--- |
| Invoice issued | `1100 Accounts Receivable` | `3000 Operating Revenue` |
| Exact / partial payment | `1020 Bank Account` | `1100 Accounts Receivable` |
| Overpayment | `1020 Bank Account` | `1100 Accounts Receivable` + `2050 Customer Overpayments` |
| Unmatched credit | `1020 Bank Account` | `1090 Unallocated Receipts Suspense` |
| Manual suspense allocation | `1090 Unallocated Receipts Suspense` | `1100 Accounts Receivable` (+ `2050` if excess) |
| Bank debit / fee (`DBIT`) | `6940 Bank Charges` | `1020 Bank Account` |
| Cancellation / correction | Opposite-side `REVERSAL` entry | Linked via `reversal_of_entry_id` |

## Running It Locally

### Requirements

- Docker (for PostgreSQL and Testcontainers)
- Java 21+ (Maven Wrapper `./mvnw` is included, so no local Maven install is needed)

### Run the Full Verification Suite

This runs unit tests, ArchUnit rules, Flyway migrations against a real PostgreSQL 16 Testcontainers instance, end-to-end and multi-threaded concurrency tests, and JaCoCo coverage gates (>= 85% overall and per core package):

```bash
./mvnw verify
```

### Start the API with PostgreSQL

```bash
docker compose up -d postgres
./mvnw spring-boot:run
```

Once running:

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI spec: `http://localhost:8080/v3/api-docs`
- Health & metrics: `http://localhost:8080/actuator/health`, `http://localhost:8080/actuator/metrics`

### Try the End-to-End Demo Script

With the service running locally, this script issues a fresh CHF QR-Bill invoice, downloads its French PDF slip, imports a matching `camt.054.001.08` notification twice (showing `idempotentReplay: true` on the second call), and prints the balanced CHF trial balance:

```bash
./scripts/demo.sh
```

## REST API Overview

| Method | Endpoint | Purpose |
| :--- | :--- | :--- |
| `POST` | `/api/v1/invoices` | Issue a Swiss invoice (QRR or SCOR) and post `Dr 1100 / Cr 3000` |
| `GET` | `/api/v1/invoices` | List invoices (`?status=OPEN\|PARTIALLY_PAID\|PAID\|OVERPAID\|CANCELLED`) |
| `GET` | `/api/v1/invoices/{id}` | Fetch invoice totals, status, and optimistic lock version |
| `POST` | `/api/v1/invoices/{id}/cancel` | Cancel an `OPEN` invoice and append an immutable reversal entry |
| `GET` | `/api/v1/invoices/{id}/qrbill` | Render a SIX QR-Bill (`?format=PDF\|SVG&language=DE\|FR\|IT\|EN`) |
| `POST` | `/api/v1/reconciliation/import` | Upload `camt.054.001.08` or `camt.053.001.08` XML (`multipart/form-data`) |
| `POST` | `/api/v1/reconciliation/import/xml` | Submit raw `application/xml` ISO 20022 payload |
| `GET` | `/api/v1/reconciliation/batches` | List import batches with status and processed/duplicate counts |
| `GET` | `/api/v1/reconciliation/manual-review` | List unresolved suspense receipts and flagged bank reversals |
| `POST` | `/api/v1/reconciliation/manual-review/{recordId}/allocate` | Allocate a suspense receipt to an open invoice |
| `POST` | `/api/v1/reconciliation/manual-review/{recordId}/acknowledge` | Acknowledge and close a non-suspense review item |
| `GET` | `/api/v1/ledger/entries` | List immutable double-entry journal entries |
| `POST` | `/api/v1/ledger/entries/{entryId}/reverse` | Append a single opposite-side reversal entry |
| `GET` | `/api/v1/ledger/trial-balance` | Compute real-time KMU trial balance (`?currency=CHF\|EUR`) |

## License

MIT — see [LICENSE](LICENSE).
