# Bank in a Box — Product & Technical Spec

Single source of truth for every agent. If code and spec disagree, the spec wins until an ADR changes it.

## 1. Goal
A small, complete bank: create an account, deposit, withdraw, view history. Backend in **Dropwizard**, frontend in **React**, shipped as **one container image plus a database** via `docker compose up`.

The app is deliberately simple. The point is that it is built end to end by a team of agents from issues, then secured and released with GitHub's platform.

## 2. Stack (initial decisions; ADR-001 may refine versions only)
| Concern | Choice |
|---|---|
| Language / runtime | Java 21 |
| Framework | Dropwizard (latest stable) — Jersey, Jackson, Jetty, Hibernate Validator |
| Data access | JDBI 3 (`dropwizard-jdbi3`), plain SQL |
| Database | PostgreSQL 16 |
| Migrations | Flyway, run at startup |
| Build | Maven, single module, shaded JAR |
| Tests | JUnit 5, AssertJ, Mockito, Dropwizard testing, Testcontainers |
| Frontend | React 18, Vite, Tailwind, Axios, @tanstack/react-query, Vitest + Testing Library |
| Packaging | Multi-stage Dockerfile; Dropwizard serves the built React app |

## 3. Repository layout (target)
```
.
├── pom.xml
├── src/main/java/com/example/bank/
│   ├── BankApplication.java        # Application, bundles, wiring
│   ├── BankConfiguration.java      # YAML config (db, cors, env overrides)
│   ├── api/                        # Request/response DTOs (records)
│   ├── core/                       # Account, Transaction, Money, TransactionType
│   ├── db/                         # JDBI DAOs, SQL objects
│   ├── resources/                  # AccountResource, TransactionResource, HealthResource
│   ├── service/                    # AccountService, LedgerService (transaction boundaries)
│   └── errors/                     # ApiError, exception mappers
├── src/main/resources/
│   ├── config.yml
│   └── db/migration/V1__init.sql
├── src/test/java/...
├── frontend/                       # Vite app (see §7)
├── Dockerfile
├── docker-compose.yml
└── specs/ docs/ .github/
```

## 4. Domain model
- `Customer { id: UUID, name, email, createdAt }`. Owns one or more accounts; email is unique, case-insensitive (ADR-006).
- `Account { id: UUID, name (nickname), email (owner's, read-only), balance (Money), availableBalance (Money), createdAt }`. `availableBalance = balance − pending holds` (ADR-007). `customerId` is not part of account-scoped read models and is returned only in the `POST /api/accounts` creation response (ADR-006).
- `Transaction { id: UUID, accountId, type, status, direction, amount (Money), reference, paymentMethod, merchant fields, category, note, createdAt, authorizedAt, postedAt, balanceAfter }`. Full definition in §11.1.
  - `type`: `DEPOSIT|WITHDRAWAL|TRANSFER_IN|TRANSFER_OUT|CARD_PAYMENT|INTEREST|FEE|REVERSAL`
  - `status`: `PENDING|POSTED|DECLINED|CANCELED|REVERSED`
- `Dispute { id: UUID, reference, transactionId, reason, narrative, status, createdAt, updatedAt, resolvedAt }` (§11.4).
- `Statement { id: UUID, accountId, periodType: MONTHLY|QUARTERLY|ANNUAL, period, periodStart, periodEnd, timezone, revision, figures, lines[], issuedAt, verificationCode, contentSha256 }`: an immutable snapshot (§13.1, ADR-010). `figures = { openingBalance, totalCredits, totalDebits, closingBalance, creditCount, debitCount, deposits, withdrawals, interest, fees, creditAdjustments, debitAdjustments }` (Money, except the counts).
- `StatementDeliveryChange { delivery: ELECTRONIC|PAPER, consentedAt, disclosureVersion, changedAt }`: append-only per customer (§13.6).
- `Notification { id: UUID, type: STATEMENT_AVAILABLE, message, statementId, accountId, createdAt, readAt }`: in-app only (§13.6).
- **Money** is a value type holding `long cents`. Never `double`/`float` anywhere in Java, SQL or generated documents.
- API represents amounts as JSON numbers with at most 2 decimal places, parsed via `BigDecimal`, converted to cents at the edge. Reject 3+ decimals with `VALIDATION_ERROR`. Stored amounts are positive; the sign is carried by `direction` and exposed as `signedAmount` (negative for debits).

## 5. API
All responses are JSON. Base path `/api`.

| Method | Path | Body / Query | Success | Description |
|---|---|---|---|---|
| POST | `/api/accounts` | `name`, `email`, `initial_deposit?` | 201 | Create a new customer and their first account |
| GET | `/api/accounts/{id}` | — | 200 | Account + balance + available balance |
| GET | `/api/accounts/{id}/transactions` | `?page=1&limit=20` + §11.3 filters (except `account_id`) | 200 | Paginated history, newest first |
| POST | `/api/accounts/{id}/deposit` | `amount`, `note?` | 201 | Deposit |
| POST | `/api/accounts/{id}/withdraw` | `amount`, `note?` | 201 | Withdraw |
| GET | `/api/health` | — | 200 | App + DB health |
| POST | `/api/accounts/{id}/transfer` | `to_account_id`, `amount`, `note?` | 201 | **Stretch** |

Customer and transaction endpoints (detail in §11.5):

| Method | Path | Body / Query | Success | Description |
|---|---|---|---|---|
| POST | `/api/customers` | `name`, `email` | 201 | Create customer |
| GET | `/api/customers/{customerId}` | — | 200 | Customer + accounts |
| POST | `/api/customers/{customerId}/accounts` | `name`, `initial_deposit?` | 201 | Open another account |
| GET | `/api/customers/{customerId}/transactions` | §11.3 filters, `page`, `limit` | 200 | Search history across accounts |
| GET | `/api/customers/{customerId}/transactions/export` | `format=csv\|xlsx\|pdf` + §11.3 filters | 200 | Download export (file) |
| GET | `/api/customers/{customerId}/transactions/{transactionId}` | — | 200 | Transaction detail |
| POST | `/api/customers/{customerId}/transactions/{transactionId}/disputes` | `reason`, `narrative?` | 201 | Open a dispute |
| GET | `/api/customers/{customerId}/disputes` | — | 200 | List disputes, newest first |
| GET | `/api/customers/{customerId}/disputes/{disputeId}` | — | 200 | Dispute status |

Statement endpoints (detail in §13.5):

| Method | Path | Body / Query | Success | Description |
|---|---|---|---|---|
| GET | `/api/customers/{customerId}/statements` | `account_id*`, `period_type*`, `year?` | 200 | List monthly, quarterly and annual statements within retention, newest first (ST-01) |
| GET | `/api/customers/{customerId}/statements/{statementId}` | — | 200 | Statement with figures and lines |
| GET | `/api/customers/{customerId}/statements/{statementId}/pdf` | `disposition=inline\|attachment` | 200 | Statement PDF (file) |
| GET | `/api/customers/{customerId}/consolidated-statements/{period}` | — | 200 | All accounts for one month, quarter or year (ST-08) |
| GET | `/api/customers/{customerId}/consolidated-statements/{period}/pdf` | `disposition` | 200 | Consolidated PDF (file) |
| GET | `/api/customers/{customerId}/reports/activity` | `from`, `to` (dates), `account_id*` | 200 | Custom-range activity report, not official (ST-04) |
| GET | `/api/customers/{customerId}/reports/activity/pdf` | same + `disposition` | 200 | Activity report PDF (file) |
| GET | `/api/customers/{customerId}/annual-summaries/{year}` | `account_id*` | 200 | Annual summary (ST-10) |
| GET | `/api/customers/{customerId}/annual-summaries/{year}/pdf` | `account_id*`, `disposition` | 200 | Annual summary PDF (file) |
| GET | `/api/customers/{customerId}/statement-preferences` | — | 200 | Delivery preference, disclosure and history |
| PUT | `/api/customers/{customerId}/statement-preferences` | `delivery`, `consent?`, `disclosureVersion?` | 200 | Change delivery preference |
| GET | `/api/customers/{customerId}/notifications` | — | 200 | In-app notifications, newest first (ST-06) |
| POST | `/api/customers/{customerId}/notifications/{notificationId}/read` | — | 200 | Mark a notification read |
| GET | `/api/statements/verify/{verificationCode}` | — | 200 | **Public** statement verification (ST-09) |

Dropwizard admin port (8081) also exposes `/healthcheck`; the DB health check must be registered there.

### Error contract
Every error: `{"error": "human message", "code": "ERROR_CODE"}`

| Situation | HTTP | code |
|---|---|---|
| Bad/missing field, amount ≤ 0, >2 decimals, bad filter/enum/instant/format; bad or not-yet-closed statement period/year/date range; missing e-delivery consent (§13) | 400 | `VALIDATION_ERROR` |
| Account not found, or not owned by the customer in the path | 404 | `ACCOUNT_NOT_FOUND` |
| Customer not found | 404 | `CUSTOMER_NOT_FOUND` |
| Transaction not found, or not owned by the customer | 404 | `TRANSACTION_NOT_FOUND` |
| Dispute not found, or not owned by the customer | 404 | `DISPUTE_NOT_FOUND` |
| Statement not found, not owned, or not yet issued for a closed period; unknown verification code | 404 | `STATEMENT_NOT_FOUND` |
| Notification not found, or not owned by the customer | 404 | `NOTIFICATION_NOT_FOUND` |
| Statement, period, report range or year before the retention window (§13.4) | 410 | `STATEMENT_OUTSIDE_RETENTION` |
| Duplicate email | 409 | `EMAIL_ALREADY_EXISTS` |
| Transaction already has an open dispute | 409 | `DISPUTE_ALREADY_OPEN` |
| Withdraw/transfer > available balance | 422 | `INSUFFICIENT_FUNDS` |
| Transaction not eligible for a dispute (§11.4) | 422 | `DISPUTE_NOT_ALLOWED` |
| Export or activity report exceeds `EXPORT_MAX_ROWS`, or any PDF exceeds a resource limit | 422 | `EXPORT_TOO_LARGE` |
| Unknown route | 404 | `NOT_FOUND` |
| Other framework HTTP failure | 4xx/5xx | `HTTP_ERROR` |
| Unhandled | 500 | `INTERNAL_ERROR` (no stack trace in body) |

Error messages never contain balances, amounts or another customer's data.

## 6. Business rules
1. Amount must be > 0 on every transaction (validated server-side and client-side).
2. Withdrawals, transfers and fees are rejected if available balance (`balance − held`) < amount (ADR-007).
3. Customer email is unique, case-insensitive (unique index on `lower(customers.email)`; ADR-006).
4. Balance changes and the matching transaction row (including `balance_after_cents` and `posting_seq`) are written in **one database transaction**.
5. Concurrent withdrawals must never overdraw: use a conditional `UPDATE ... WHERE balance - held >= :amount` or `SELECT ... FOR UPDATE`. An integration test must prove it with parallel requests.
6. An `initial_deposit` greater than 0 creates the account and a DEPOSIT transaction atomically.
7. **Balance equals the signed sum of the account's POSTED transactions** (reversed originals are stored as POSTED; ADR-007). Held amount equals the sum of PENDING transactions. Every POSTED row's `balanceAfter` equals the signed sum of POSTED rows up to its `posting_seq`. Tests must assert all three.
8. Every customer-scoped request checks ownership; another customer's resource returns the same 404 as a missing one (ADR-006).
9. Transaction rules in §11.2, dispute rules in §11.4, search semantics in §11.3 (ADR-008), export rules in §11.6 (ADR-009), statement rules in §13 (ADR-010).
10. **Every statement reconciles**, whatever its period type (monthly, quarterly or annual): `openingBalance + totalCredits − totalDebits = closingBalance`, and `closingBalance` equals the signed sum of the account's POSTED rows with `postedAt < periodEndAt`. `openingBalance` equals the previous statement's `closingBalance` for the same period type. In addition, `totalCredits = deposits + interest + creditAdjustments` and `totalDebits = withdrawals + fees + debitAdjustments`. Tests must assert all of these for every period type, including across a DST change with `BANK_TIMEZONE=America/New_York`.
11. `postedAt` is assigned with the database clock while the account row lock is held, so it is non-decreasing in `posting_seq` per account (ADR-010 D1). A regression test must prove it under concurrent postings.

## 7. Frontend
Pages: **Home** (search by account ID or create), **Account Dashboard**, **Create Account modal**, plus the transaction pages:

- **Customer overview** `/customers/:customerId`: account cards (nickname, masked ID, balance and available balance), "Open account", link to the explorer.
- **Transactions explorer** `/customers/:customerId/transactions`: search box (`q`), filters (account, date range, amount range, category, type, status), sort, page controls, Export menu (CSV/XLSX/PDF). Filters live in the URL query string so views are shareable and survive refresh. Pending rows are labelled "Pending" in text (not colour alone) and show no running balance; declined/canceled rows are muted with a text label.
- **Transaction detail drawer**: all §11.1 fields; unknown fields shown as "Not available", never invented; reversal relationship linked; "Report a problem" opens the dispute modal when eligible, otherwise explains why not.
- **Dispute modal**: reason select, optional narrative (≤ 1,000 chars), review step, explicit submit; receipt shows the dispute reference and status. Copy must not promise a refund or a timeline.
- **Disputes list** `/customers/:customerId/disputes`: reference, transaction, status, dates.
- States: loading skeleton with an announced state; distinct empty ("No transactions yet"), no-matches ("No transactions match these filters") and error states; filters preserved on recoverable errors; `EXPORT_TOO_LARGE` tells the user to narrow filters.
- Statement pages are specified in §13.7.

Dashboard: large "vault" balance, deposit and withdraw forms side by side, scrollable history with type icons and timestamps. Single column on mobile, two columns on desktop.

UX requirements:
- Optimistic UI with a pending state for deposit/withdraw; roll back on error.
- Invalidate and refetch balance and history after every mutation.
- Client validation before any call; backend `error` shown inline.
- Empty history: "No transactions yet — make your first deposit".
- Components under ~150 lines each.

### Design system — "vault modernism"
| Token | Value |
|---|---|
| Background | `#0F1117` |
| Surface | `#1A1D27` |
| Border | `#2A2D3E` |
| Accent | `#4F8EF7` |
| Success | `#34D399` |
| Danger | `#F87171` |
| Text / muted | `#E8EAF0` / `#8B8FA8` |

Type: Inter (700/800 for balances, 400/500 for UI); JetBrains Mono for account IDs and amounts. Signature element: large tabular-numeric balance with a subtle animated gradient shimmer on load.

## 8. Serving & container
- Dropwizard serves the compiled React app at `/` and the API under `/api`; unknown non-API paths fall back to `index.html`.
- Dev: Vite on 5173 proxies `/api` to 8080. CORS allows `http://localhost:5173` only when `ENV != production`.
- Dockerfile, 3 stages: `node:20-alpine` (frontend build) → `maven:3-eclipse-temurin-21` (package, copy dist into `target/classes/assets` or equivalent) → slim JRE 21 runtime, non-root user, `EXPOSE 8080`.
- `docker-compose.yml`: `app` + `postgres:16-alpine` with a named volume; app healthcheck on `/api/health`; `docker compose down && up` preserves data.
- **Size target:** app image under 250 MB (the original Go spec's 50 MB is not realistic for a JVM; a jlink runtime is an optional stretch).

## 9. Configuration (env overrides)
| Variable | Default | Purpose |
|---|---|---|
| `PORT` | 8080 | Application port |
| `ADMIN_PORT` | 8081 | Dropwizard admin port |
| `DB_URL` | `jdbc:postgresql://localhost:5432/bank` | JDBC URL |
| `DB_USER` / `DB_PASSWORD` | `bank` / `bank` (dev only) | Credentials; never committed for non-dev |
| `ENV` | `development` | `production` disables dev CORS |
| `EXPORT_MAX_ROWS` | `10000` | Row cap for exports (ADR-009) |
| `DISPUTE_WINDOW_DAYS` | `60` | Days after `postedAt` during which a dispute may be opened (§11.4) |
| `CARD_HOLD_EXPIRY_DAYS` | `7` | Days before an uncaptured card hold is canceled (ADR-007) |
| `BANK_TIMEZONE` | `UTC` | IANA zone for statement periods and business dates (ADR-010); invalid or changed after issuance → startup fails |
| `STATEMENT_RETENTION_MONTHS` | `84` | Number of most recent closed months a customer can access (1–1200; ADR-010) |

## 10. Definition of done (every issue)
- Acceptance criteria in the issue are met and checked off in the PR.
- `mvn verify` (and `npm test` where relevant) pass in CI.
- No new CodeQL, dependency-review, or secret-scanning findings.
- Docs touched if behaviour or config changed.
- PR description links the issue with `Closes #N`.

## 11. Transactions
Epic #103 (TX-01 to TX-13). Decisions: ADR-006 (customers), ADR-007 (lifecycle), ADR-008 (search), ADR-009 (exports). Must-haves drive the design; should-haves (TX-07 to TX-09, TX-12) fit without a redesign as noted.

### 11.1 Transaction fields (API)
| Field | Type | Notes |
|---|---|---|
| `id`, `accountId` | UUID | |
| `reference` | string | `BX-` + 10 Crockford base32 chars, unique, human-readable (TX-02) |
| `type` | enum | §4; `CARD_PAYMENT`, `INTEREST`, `FEE`, `REVERSAL` are created internally only |
| `status` | enum | `PENDING`, `POSTED`, `DECLINED`, `CANCELED`, `REVERSED` (derived: a POSTED row that a reversal references) |
| `direction` | `CREDIT\|DEBIT` | |
| `amount` | Money > 0 | magnitude |
| `signedAmount` | Money | negative for debits |
| `currency` | `"USD"` | single currency in this demo |
| `paymentMethod` | enum | `CARD`, `ONLINE_BANKING`, `INTERNAL_TRANSFER`, `SYSTEM` |
| `merchantName` | string? | display name (simulated; enrichment TX-09 may improve it) |
| `merchantDescription` | string? | original raw descriptor |
| `merchantCategoryCode` | string? | 4-digit MCC (simulated) |
| `cardLast4` | string? | last 4 of a synthetic card; never a full number |
| `category` | enum | `GROCERIES`, `DINING`, `TRAVEL`, `TRANSPORT`, `UTILITIES`, `HOUSING`, `SHOPPING`, `ENTERTAINMENT`, `HEALTH`, `EDUCATION`, `INCOME`, `TRANSFERS`, `CASH`, `FEES_AND_INTEREST`, `OTHER` |
| `categorySource` | `AUTO\|CUSTOMER` | `CUSTOMER` reserved for TX-08 |
| `customCategory` | object? | TX-08: customer-scoped `{id: UUID, name: string}`; when present, the effective category, with `categorySource = CUSTOMER`. Otherwise `category` is effective. |
| `note` | string? | |
| `createdAt` | instant | transaction date shown to users; authorisation time for card payments |
| `authorizedAt` | instant? | card payments only |
| `postedAt` | instant? | POSTED/REVERSED only |
| `balanceAfter` | Money? | running balance (TX-04); present for POSTED/REVERSED only, omitted otherwise |
| `reversesTransactionId` | UUID? | on `REVERSAL` rows |
| `reversedByTransactionId` | UUID? | on reversed originals |
| `declineReason` | string? | on DECLINED rows |
| `dispute` | object? | detail endpoint only: `{id, reference, status}` of the latest dispute |

### 11.2 Rules
1. Lifecycle: `PENDING → POSTED | CANCELED`; `DECLINED` and `POSTED` are created directly. Stored POSTED rows are immutable; reversal is a separate `REVERSAL` row (at most one per original). Nothing is deleted.
2. Pending card holds reduce `availableBalance`, not `balance`; an authorisation exceeding available balance is recorded as `DECLINED` with no balance effect. Uncaptured holds are canceled after `CARD_HOLD_EXPIRY_DAYS`.
3. Transfer response privacy: API responses for a transfer are caller-scoped and MUST include only transaction data for accounts owned by the caller. For transfers where the counterparty account is owned by a different customer, only the caller's leg is returned; the other leg MUST NOT be returned. Fields derived from another account's state (including `balanceAfter`) are never disclosed across customers.
3. `balanceAfter` is written in the same DB transaction as the balance update and ordered by an account-specific `posting_seq`; it is never computed from a page of results.
4. Categories are assigned automatically on insert (ADR-007 rules); later TX-08 overrides set `categorySource = CUSTOMER` and never touch amounts or status. Custom categories use `customCategory` alongside the fixed taxonomy; labels are customer-owned metadata.
5. Near-real-time (TX-03): history reads go straight to the ledger tables; a mutation is visible on the next request. The UI refetches after mutations and polls the explorer every 30 s while visible.
6. Recurring payments (TX-12, should) will be detected over `merchantName` + amount + cadence into a separate table; no change to `transactions`.

### 11.3 Search and filters (ADR-008)
Query parameters on `GET /api/customers/{customerId}/transactions`, `GET /api/accounts/{id}/transactions` (no `account_id`) and the export endpoint:
`q`, `account_id` (repeatable), `from` (inclusive ISO-8601 instant), `to` (exclusive), `min_amount`, `max_amount` (inclusive, magnitude), `category`, `custom_category_id` (UUID; reserved for TX-08), `type`, `status` (each repeatable), `sort` (`date_desc` default, `date_asc`, `amount_desc`, `amount_asc`), `page` (≥1, default 1), `limit` (1–100, default 20).
- `q` matches merchant name, merchant description, note or reference (case-insensitive substring), or the exact amount when `q` is a valid money value.
- Different parameters AND together; repeated values OR together. `from ≥ to` or `min_amount > max_amount` → 400.
- `category` matches the fixed taxonomy even when a custom category is present; `custom_category_id` matches the custom category within the authorized account scope. Unknown or other customers' IDs match no rows.
- An `account_id` not owned by the customer → 404 `ACCOUNT_NOT_FOUND`.
- Target: p95 ≤ 250 ms on a 900,000-row seeded dataset at `limit=20`.

### 11.4 Disputes (TX-11)
- **Eligible**: stored status POSTED, not already reversed, `direction = DEBIT`, type `CARD_PAYMENT`, `WITHDRAWAL` or `FEE`, and `postedAt` within the last `DISPUTE_WINDOW_DAYS` (default 60). Anything else → 422 `DISPUTE_NOT_ALLOWED` (message says why, e.g. "pending transactions cannot be disputed yet").
- **One open dispute per transaction**: a second dispute while one is `SUBMITTED` or `UNDER_REVIEW` → 409 `DISPUTE_ALREADY_OPEN`. Enforced by a partial unique index on `disputes(transaction_id) WHERE status IN ('SUBMITTED','UNDER_REVIEW')`, which also makes a retried submit safe. After `RESOLVED_DECLINED` a new dispute may be opened while still in the window.
- **Request**: `reason` ∈ `UNRECOGNIZED`, `DUPLICATE_CHARGE`, `INCORRECT_AMOUNT`, `GOODS_NOT_RECEIVED`, `OTHER`; `narrative` optional, ≤ 1,000 chars, required when `reason = OTHER`.
- **States**:
  ```
  SUBMITTED ──► UNDER_REVIEW ──► RESOLVED_REFUNDED
                     │
                     └─────────► RESOLVED_DECLINED
  ```
  Only creation (`SUBMITTED`) is a public action. Later transitions are simulated by an internal job (no public endpoint). `RESOLVED_REFUNDED` posts a `REVERSAL` for the full amount in the same DB transaction as the state change. `resolvedAt` is set on either resolution.
- `reference`: `DP-` + 10 Crockford base32 chars. The 201 response is returned only after the row is committed.
- The API and UI never promise a refund or a timeline.

### 11.5 Endpoint responses
| Endpoint | Success body | Errors |
|---|---|---|
| `POST /api/customers` | 201 `Customer` | 400, 409 `EMAIL_ALREADY_EXISTS` |
| `GET /api/customers/{customerId}` | 200 `Customer` (with `accounts`) | 400, 404 `CUSTOMER_NOT_FOUND` |
| `POST /api/customers/{customerId}/accounts` | 201 `Account` | 400, 404 `CUSTOMER_NOT_FOUND` |
| `GET /api/customers/{customerId}/transactions` | 200 `TransactionPage` | 400, 404 `CUSTOMER_NOT_FOUND` / `ACCOUNT_NOT_FOUND` |
| `GET /api/accounts/{id}/transactions` | 200 `TransactionPage` | 400, 404 `ACCOUNT_NOT_FOUND` |
| `GET /api/customers/{customerId}/transactions/export` | 200 file | 400, 404 `CUSTOMER_NOT_FOUND` / `ACCOUNT_NOT_FOUND`, 422 `EXPORT_TOO_LARGE` |
| `GET /api/customers/{customerId}/transactions/{transactionId}` | 200 `TransactionDetail` | 400, 404 `CUSTOMER_NOT_FOUND` / `TRANSACTION_NOT_FOUND` |
| `POST /api/customers/{customerId}/transactions/{transactionId}/disputes` | 201 `Dispute` | 400, 404 `CUSTOMER_NOT_FOUND` / `TRANSACTION_NOT_FOUND`, 409 `DISPUTE_ALREADY_OPEN`, 422 `DISPUTE_NOT_ALLOWED` |
| `GET /api/customers/{customerId}/disputes` | 200 `DisputeList` | 400, 404 `CUSTOMER_NOT_FOUND` |
| `GET /api/customers/{customerId}/disputes/{disputeId}` | 200 `Dispute` | 400, 404 `CUSTOMER_NOT_FOUND` / `DISPUTE_NOT_FOUND` |

Every endpoint may also return 500 `INTERNAL_ERROR`. `specs/openapi.yaml` is the field-level contract.

### 11.6 Exports (TX-10, ADR-009)
- Formats: CSV (Apache Commons CSV), XLSX (Apache POI SXSSF), PDF (Apache PDFBox). CSV/XLSX streamed; PDF rendered to bounded file-backed storage before sending.
- All rows matching the filters (ignores `page`/`limit`); more than `EXPORT_MAX_ROWS` (default 10,000) → 422 `EXPORT_TOO_LARGE` before any bytes are sent.
- PDF text, page and document-size limits also return 422 `EXPORT_TOO_LARGE` before any bytes are sent, including for oversized existing data (ADR-009).
- Amounts rendered from `long` cents as text; no floating point. Free-text cells starting with `= + - @ \t \r` are prefixed with `'`.
- `Content-Disposition: attachment; filename="transactions-{yyyyMMdd'T'HHmmss'Z'}.{ext}"`, `Cache-Control: no-store`.
- The PDF is labelled "Activity export — not an official statement" (statements: #106).

### 11.7 Access model
No authentication in this demo. **A customer UUID is a bearer capability**, like account UUIDs: whoever holds it can read and dispute that customer's transactions. Ownership is still checked on every request so one customer's capability never reaches another customer's data. Real authentication and authorization are out of scope (ADR-006); §12 defines what a production profile requires.

### 11.8 Simulated vs real
| Real (implemented against the ledger) | Simulated (synthetic data/jobs) |
|---|---|
| Customers, accounts, ownership checks | Card authorisations, captures and expiry (#111) |
| Postings, balances, available balance, holds arithmetic | Merchant names, raw descriptors, MCCs, `cardLast4` |
| References, running balance, invariants | Interest and fee schedules |
| Search, filters, exports | Dispute review and resolution (internal job) |
| Dispute submission and one-open rule | Category rules' MCC table (static) |
| | Authentication and authorization (none) |

## 12. Retail Banking — Transactions & Statements (proposed profile)
**Status:** Proposed v1.0 · **Product owner:** Retail Digital Banking (role) · **Scope:** authenticated web/mobile, checking and savings · **Date:** 2026-12-21

This section is a **target profile**, not the current demo contract. §1–§11 describe what the demo builds; where they differ from this section, the demo behaviour is listed in §12.9. Until the open decisions in §12.8 are resolved by the bank, anything built for this profile uses **synthetic adapters only**. The demo's statement API and model are in §13 (ADR-010, #106) and satisfy §12.4 J2–J3 and §12.5 except where §12.9 lists a gap.

### 12.1 Vision and outcomes
Enable customers to find, understand, reconcile and retrieve trustworthy financial activity without visiting a branch or calling support. The authoritative ledger remains the system of record; this experience is a read-oriented projection with narrowly scoped customer self-service.

Success measures (proposed pilot goals; calibrate against actual baseline):
- ≥ 95% task completion for finding a transaction and downloading a statement.
- Median task duration ≤ 45 seconds.
- ≥ 99.9% successful eligible statement retrieval.
- No cross-customer disclosures.
- 20% fewer statement-copy support contacts versus baseline.

Instrument aggregate task outcomes **without** collecting transaction descriptions or balances in analytics.

### 12.2 Users and entitlements
| Actor | Capabilities |
|---|---|
| Primary account holder | View eligible accounts, transaction history, official statements and allowed self-service |
| Joint holder | Same capabilities only if the account entitlement explicitly permits them; no automatic access to other accounts |
| Read-only delegate | View or download only where specific scopes and bank policy permit; no dispute creation or preference changes unless explicitly granted |
| Bank operations | Authorized back-office workflows outside the customer API; operational investigation via audited separate access |
| Service identities | Ingest ledger events and statements, run read-model reconciliation; no customer impersonation |

Access always derives from the **authenticated subject plus active entitlements**, never from a client-provided customer ID.

### 12.3 Scope and milestones
| Release | In scope |
|---|---|
| R1 — MVP | Account summary; pending/posted/reversed transactions; details, balance, filtering, search, cursor paging; monthly statement list, preview and PDF; accessibility, reconciliation, audit, errors |
| R2 — Self-service | CSV activity export; dispute submission/status; statement notification and paperless preferences |
| R3 — Intelligence | Categories, labels/notes, merchant enrichment, recurring-payment indicators, spending analytics, annual/custom summaries |
| R4 — Optional | Grounded natural-language search and read-only insights; future forecasts explicitly labelled estimates |

**Not in scope:** money movement, payment initiation, account opening, credit decisions, changing ledger entries, issuing official statements from arbitrary ranges, automatic dispute adjudication, third-party sharing portals, investment accounts, real card data. No AI access to live financial data in R1–R3.

### 12.4 Core journeys
- **J1 Find and investigate a charge.** Sign in → choose account → see balances and data timestamp → filter/search → inspect detail → if unrecognized, use the R2 dispute path. Pending activity has no posted running balance. Show merchant display name plus original description where available. Never show full card or account numbers.
- **J2 Reconcile activity.** Select account and date range → view ordered posted transactions and signed amounts → compare statement opening balance, credits, debits and closing balance → download official statement. Pending activity is separate and not included in official statement totals.
- **J3 Retrieve statement.** Choose account → year/month → view metadata and accessible preview → request PDF → receive authorized download. Empty history explains availability; a missing or withdrawn document is never replaced by a fabricated PDF.
- **J4 Dispute an unfamiliar transaction (R2).** Open eligible posted transaction → choose reason and optional narrative → review → explicit submit → receipt/reference → view status. Do not promise refund or timing. Ineligible activity shows the bank support path; no duplicate case while one is active.
- **J5 Manage delivery (R2).** View current paperless setting and disclosure → affirmative choice with confirmation → recorded consent and effective date → notification on availability (if enabled). Never send statement attachments or account balances in notifications.
- **J6 Understand spending (R3).** Select date/account scope → show categorized settled activity and net cash flow → drill into constituent transactions. Transfers are excluded from income/spend when confidently identified; unknown transfers are disclosed separately.

### 12.5 Domain and lifecycle
- An account is denominated in one ISO 4217 currency; R1 is USD only. Ledger balance and available balance are distinct **source-provided** amounts; available balance is never derived from visible transactions.
- Amounts are signed integer minor units: negative debits, positive credits. Zero amounts are rejected from monetary activity. No floating-point money. The API serializes integers as **decimal strings**.
- Customer-visible status: `PENDING`, `POSTED`, `REVERSED`, `CANCELED`. A pending authorization may expire/cancel or link to a separately identified posting; it is never summed with its posting. A reversal is a separate signed posted record referencing the original; the original may display `REVERSED` but remains in booked totals; both booked entries stay immutable. Pending and canceled entries have no running balance. No silent deletion.
- Ledger order is a monotonically increasing, account-specific posting sequence — not user-facing date or ingestion order. The bank business date is authoritative for statement membership. Running balance comes from the ledger or a fully verified sequence, never from only the displayed page.
- Statement periods are half-open business dates `[start, end)`, displayed in the bank-configured timezone (`America/New_York` in fixtures). A published statement is immutable; corrections issue a new revision that supersedes the old one, preserving access per bank policy. Official statement documents and metadata originate in the statement service.
- A statement reconciles: `opening + Σ booked signed entries = closing`, independent of pending authorizations. Credits and debits are positive-magnitude totals. A statement is an as-issued snapshot; later corrections go through a reconciliation workflow, never an overwritten statement.

### 12.6 UX principles
- **Overview:** account selector, masked number, ledger and available balances, last-updated time, transaction search, status/type/date filters, recent activity, statement shortcut.
- **List:** clear sign and currency; pending vs booked distinguished by text, not colour alone; accessible sorting and pagination; meaningful merchant text and status; newest first by default; running balance only on booked entries.
- **Detail:** merchant and original description, status, signed amount, payment method, reference, posted and authorized dates, reversal relationship; unknown fields disclosed rather than invented.
- **Statements:** date range, revision, availability, PDF file size (if known), opening/closing and credit/debit totals. Preview metadata in accessible HTML even when an accessible PDF is not available; refer an inaccessible official PDF to support.
- **States:** loading skeleton with announced state; distinct no-data / no-matches / error / stale states; filters preserved on recoverable failures; no financial values in public error banners.
- **Mobile and a11y:** responsive single column; keyboard-operable controls, screen-reader labels, focus management, locale-aware currency and dates.

### 12.7 Critical invariants and failure behaviour
1. Every resource access reauthorizes against active account entitlements; identifiers alone grant nothing.
2. Neither the API nor customer edits mutate ledger amounts, booked status or official documents.
3. Ingestion is idempotent and atomic by source event ID; a missing sequence or inconsistent balances quarantine the projection and raise an alert; the UI shows the last reconciled state with a stale indication.
4. For financial data, fail closed if entitlement or integrity checks fail. Never show fabricated zero balances, a fake statement, or another account's data.
5. Pagination uses opaque signed cursors bound to principal, account, normalized filters, snapshot watermark and expiry. Changing any of them requires a fresh cursor.
6. Dispute and consent writes require authorization, reason/validation and idempotency; asynchronous downstream delivery tracks confirmed status and never claims submission success before durable acceptance.
7. Sensitive downloads are authorized per request, audited and non-cacheable; no public object URLs.
8. Optional insights never replace official ledger facts or create banking actions without explicit approval.

### 12.8 Release gates and open decisions
- **R1 gate:** backlog items B-01 to B-08 accepted; all fixtures reconcile; isolation proven; availability and disaster-recovery exercise verified in staging; accessibility and official document delivery validated.
- **R2/R3 gates:** tracked in the backlog; bank policy approval is required for disputes, consent and notifications before enabling.
- **Open decisions requiring bank validation:** entitlement matrix for joint/delegate access; historical lookback and retention; business dates and ledger event contract; official statement generation/revision policy; dispute eligibility and consumer disclosures; authenticated session and step-up policy; paperless consent and effective dates; regulatory jurisdiction; accessibility of source PDFs; operational SLOs and volume forecasts; currency support.

### 12.9 Demo conformance (gap list)
Where the demo (§1–§11) knowingly differs from this profile. Each gap needs its own ADR/issue before the profile is adopted.

| Profile requirement | Demo behaviour | Reason |
|---|---|---|
| Authenticated subject + entitlements (§12.2, §12.7.1) | UUID bearer capabilities, ownership checks only (ADR-006) | No authn in the demo |
| Money as signed minor-unit decimal strings (§12.5) | JSON decimal numbers + `direction`/`signedAmount` (ADR-002) | Existing API contract |
| Signed opaque cursors (§12.7.5) | `page`/`limit`/`total` (ADR-008) | Existing contract; page numbers in UI |
| Pending links to a separate posting (§12.5) | In-place `PENDING → POSTED` capture (ADR-007) | One row cannot be double-counted |
| Source-provided available balance (§12.5) | `balance − held` maintained in the same DB (ADR-007) | Demo is its own ledger |
| Statuses `PENDING/POSTED/REVERSED/CANCELED` | Adds `DECLINED` (TX epic) | Declined authorisations kept for history |
| Ingestion by source event ID, quarantine, stale state (§12.7.3) | Not applicable: writes go directly to the ledger tables | No upstream ledger |
| Audited sensitive downloads (§12.7.7) | `Cache-Control: no-store`; no audit log yet | Follow-up issue |
| Dispute idempotency (§12.7.6) | One-open-dispute unique index makes retries safe; no `Idempotency-Key` header | Sufficient for single-writer demo |
| CSV export in R2; categories in R3 | CSV/XLSX/PDF and categories delivered with the TX epic | Epic #103 priorities |
| Statements originate in a statement service (§12.5) | Generated in-app from the ledger by a scheduled job (ADR-010) | Demo is its own ledger |
| Corrections issue a superseding revision (§12.5) | `revision` is always 1; no correction workflow | Booked rows are immutable; follow-up issue |
| Bank timezone `America/New_York` in fixtures (§12.5) | `BANK_TIMEZONE` defaults to `UTC`; statement tests use `America/New_York` | Predictable demo default |
| Notification on availability (§12.4 J5) | In-app only; no email, SMS or push | No secrets or outbound personal data |
| Every access reauthorizes (§12.7.1) | `GET /api/statements/verify/{code}` is public; an 80-bit code is the capability; no rate limiting yet | ST-09; follow-up issue |
| Retention per bank policy (§12.8) | `STATEMENT_RETENTION_MONTHS` hides older statements (410); nothing is purged | Purge policy is a bank decision |

## 13. Statements
Epic #104 (ST-01 to ST-10). Decisions: ADR-010. Money is `long` cents end to end (ADR-002). The API uses the §4 JSON decimal representation. The canonical form used for hashing uses integer-cent strings.

### 13.1 Model
| Concept | Definition |
|---|---|
| Period | `periodType` is `MONTHLY`, `QUARTERLY` or `ANNUAL` (ST-01). A period is one calendar month, quarter (Jan–Mar, Apr–Jun, Jul–Sep, Oct–Dec) or year in `BANK_TIMEZONE`, half-open `[periodStart, periodEnd)` business dates. `periodStartAt`/`periodEndAt` are the matching instants (`date.atStartOfDay(zone)`). `period` is `YYYY-MM`, `YYYY-Qn` or `YYYY`. A monthly period starts at the previous monthly statement's `periodEndAt`, so periods never overlap or leave gaps. The bank timezone is fixed after the first statement is issued (ADR-010 D1). A quarterly or annual period spans its constituent monthly periods exactly; in the quarter or year when the account opened, it starts at the account's first month. |
| Membership | Stored-POSTED rows with `periodStartAt ≤ postedAt < periodEndAt`, ordered by `posting_seq`. This includes reversed originals and `REVERSAL` rows. PENDING, DECLINED and CANCELED rows are never included. Posting date = `postedAt` in the bank zone. |
| Statement | Immutable snapshot per account, period type and period (`revision` = 1). The header holds the account nickname and customer name as issued, plus period type, period, timezone, figures, `lineCount`, `issuedAt`, `verificationCode` and `contentSha256`. |
| Statement line | `lineNumber`, `transactionId`, `reference`, `postingDate`, `transactionDate` (`createdAt`), `postedAt`, `type`, `direction`, `amount`, `signedAmount`, `description` (merchant name, else note, else type label), `balanceAfter`, `reversed` (reversal posted before `periodEndAt`), `reversesTransactionId?`. |
| Figures (ST-05) | `openingBalance`, `totalCredits`, `totalDebits` (positive magnitudes), `closingBalance`, `creditCount`, `debitCount`, and the breakdown as positive magnitudes by line type: `deposits` (`DEPOSIT` + `TRANSFER_IN`), `withdrawals` (`WITHDRAWAL` + `TRANSFER_OUT` + `CARD_PAYMENT`), `interest` (`INTEREST`), `fees` (`FEE`), and `creditAdjustments` / `debitAdjustments` (`REVERSAL` lines, by direction). |
| Content hash | SHA-256, lowercase hex, over the RFC 8785 canonical JSON of the snapshot including `periodType` (`schemaVersion: "statement-v1"`, amounts as integer-cent strings, instants with microseconds, UTC). |
| Verification code | `SV-` + 16 Crockford base32 chars (80 random bits), unique, printed on every PDF page. |

### 13.2 Generation
1. A job runs at startup and then every 60 minutes, guarded by a PostgreSQL advisory lock. For every account it generates each missing closed monthly period (`periodEndAt ≤ now`), oldest first. The first period is the month containing the account's creation (opening balance 0) or the retention horizon, whichever is later. Months with no activity still get a statement.
2. **Quarterly and annual statements.** After the monthly pass, the job builds every missing closed quarterly and annual statement whose constituent monthly statements all exist. It does this from the stored monthly snapshots:
   - opening = the first month's opening, and closing = the last month's closing;
   - every other figure is the `long` sum of the months' figures;
   - lines = the months' lines in `posting_seq` order, renumbered from 1; in the new snapshot, recompute each line's `reversed` flag from reversal links with `postedAt < periodEndAt` for the quarterly or annual period, leaving the stored monthly snapshots unchanged.

   It then runs the same §13.3 checks against the ledger before inserting. Each quarterly and annual statement has its own verification code and hash.
3. Each statement is one DB transaction:
   - lock the account row `FOR SHARE`, which waits for in-flight postings;
   - read the rows and run the §13.3 checks;
   - insert the statement, its lines and an optional notification (§13.6).
4. **Idempotent:** a unique index on `(account_id, period_type, period_key, revision)` with `INSERT ... ON CONFLICT DO NOTHING` ensures that reruns, restarts or two instances produce exactly one statement per account, period type and period.
5. Statements and lines are never updated or deleted. Database triggers reject `UPDATE`/`DELETE`.
6. **Timezone lock:** the first issuance stores the configured IANA zone ID in a locked singleton database row in the same transaction as the statement. Every issuance locks and checks that row; its ID cannot be changed or cleared once set. A different ID fails startup, or, if an instance started before the first issuance, stops its generation and makes the `statements` health check unhealthy. Changes before first issuance and DST transitions within the same zone remain allowed. Tests must cover a change before issuance, rollback of a failed first issuance, a UTC January statement followed by an attempted `America/New_York` restart, the reverse change, concurrent instances with different zones, and contiguous advancing periods across DST in an unchanged zone.

### 13.3 Reconciliation and integrity
These rules apply identically to `MONTHLY`, `QUARTERLY` and `ANNUAL` statements.
- `openingBalance + totalCredits − totalDebits = closingBalance`. Enforced in the service and by a table `CHECK`.
- `totalCredits = deposits + interest + creditAdjustments` and `totalDebits = withdrawals + fees + debitAdjustments`. Also enforced by table `CHECK`s.
- `closingBalance` = signed sum of POSTED rows with `postedAt < periodEndAt` = the last such row's `balanceAfter` (or `openingBalance` when the period has no lines).
- `openingBalance` = the `closingBalance` of the previous statement of the same period type, when one exists, and equals the posted balance at `periodStartAt`.
- Lines have contiguous `posting_seq` continuing the previous period, non-decreasing `postedAt`, and each `balanceAfter` = previous balance + `signedAmount`.
- Pending activity is excluded and stated as such on every document. Available balance never appears on a statement.
- **Fail closed:** a failed check writes nothing. It logs the account ID and period only, without amounts, and increments `statements.integrity_failures`. The admin health check `statements` then reports unhealthy. The API keeps returning 404 `STATEMENT_NOT_FOUND` for that period. A fabricated or partial statement is never produced.
- The content hash is recomputed on every read (JSON, PDF, verify). A mismatch returns 500 `INTERNAL_ERROR` and raises the same alert.

### 13.4 Retention
- `horizonMonth` = current month in `BANK_TIMEZONE` − `STATEMENT_RETENTION_MONTHS` (default 84). A statement of any period type is within retention when the first month it covers is ≥ `horizonMonth`. Quarterly and annual statements are generated only when all their months are within the horizon.
- Out of retention → 410 `STATEMENT_OUTSIDE_RETENTION`. This applies to:
  - a statement, its PDF and its verification;
  - a consolidated period;
  - an activity report with `from` before the first day of `horizonMonth`;
  - an annual summary whose January is before `horizonMonth`.
- The list endpoint omits out-of-retention statements and returns `retentionStartMonth`.
- Ownership is checked before retention: another customer's statement is always 404.
- Nothing is purged. Rows stay in the database and the job never generates periods before the horizon.

### 13.5 API
| Endpoint | Success body | Errors |
|---|---|---|
| `GET /api/customers/{customerId}/statements` | 200 `StatementList` | 400, 404 `CUSTOMER_NOT_FOUND` / `ACCOUNT_NOT_FOUND` |
| `GET /api/customers/{customerId}/statements/{statementId}` | 200 `Statement` | 400, 404 `CUSTOMER_NOT_FOUND` / `STATEMENT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION` |
| `GET /api/customers/{customerId}/statements/{statementId}/pdf` | 200 PDF | 400, 404 `CUSTOMER_NOT_FOUND` / `STATEMENT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION`, 422 `EXPORT_TOO_LARGE` |
| `GET /api/customers/{customerId}/consolidated-statements/{period}` | 200 `ConsolidatedStatement` | 400, 404 `CUSTOMER_NOT_FOUND` / `STATEMENT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION` |
| `GET /api/customers/{customerId}/consolidated-statements/{period}/pdf` | 200 PDF | 400, 404 `CUSTOMER_NOT_FOUND` / `STATEMENT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION`, 422 `EXPORT_TOO_LARGE` |
| `GET /api/customers/{customerId}/reports/activity` | 200 `ActivityReport` | 400, 404 `CUSTOMER_NOT_FOUND` / `ACCOUNT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION`, 422 `EXPORT_TOO_LARGE` |
| `GET /api/customers/{customerId}/reports/activity/pdf` | 200 PDF | 400, 404 `CUSTOMER_NOT_FOUND` / `ACCOUNT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION`, 422 `EXPORT_TOO_LARGE` |
| `GET /api/customers/{customerId}/annual-summaries/{year}` | 200 `AnnualSummary` | 400, 404 `CUSTOMER_NOT_FOUND` / `ACCOUNT_NOT_FOUND` / `STATEMENT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION` |
| `GET /api/customers/{customerId}/annual-summaries/{year}/pdf` | 200 PDF | 400, 404 `CUSTOMER_NOT_FOUND` / `ACCOUNT_NOT_FOUND` / `STATEMENT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION`, 422 `EXPORT_TOO_LARGE` |
| `GET /api/customers/{customerId}/statement-preferences` | 200 `StatementPreferences` | 400, 404 `CUSTOMER_NOT_FOUND` |
| `PUT /api/customers/{customerId}/statement-preferences` | 200 `StatementPreferences` | 400, 404 `CUSTOMER_NOT_FOUND` |
| `GET /api/customers/{customerId}/notifications` | 200 `NotificationList` | 400, 404 `CUSTOMER_NOT_FOUND` |
| `POST /api/customers/{customerId}/notifications/{notificationId}/read` | 200 `Notification` | 400, 404 `CUSTOMER_NOT_FOUND` / `NOTIFICATION_NOT_FOUND` |
| `GET /api/statements/verify/{verificationCode}` | 200 `StatementVerification` | 400, 404 `STATEMENT_NOT_FOUND`, 410 `STATEMENT_OUTSIDE_RETENTION` |

Every endpoint may also return 500 `INTERNAL_ERROR`. `specs/openapi.yaml` is the field-level contract.

- **List (ST-01):** `account_id` (repeatable; must be owned, else 404 `ACCOUNT_NOT_FOUND`), `period_type` (repeatable `MONTHLY|QUARTERLY|ANNUAL`, default all; any other value → 400) and `year` filter the list. `year` matches the year in which the period ends. Results are sorted newest `periodEnd` first, then `ANNUAL`, `QUARTERLY`, `MONTHLY`, then account nickname. There is no paging, because the list is bounded by retention × accounts × 17 statements a year.
- **Consolidated (ST-08):** `period` must be `YYYY-MM`, `YYYY-Qn` or `YYYY` and closed, else 400. Its format selects the period type.
  - It includes every account of the customer created before the period end.
  - If any of their statements of that type and period is missing, or the customer has no such account, the request returns 404 `STATEMENT_NOT_FOUND`.
  - Totals are `long` sums of the per-account figures, including the breakdown, and include transfers between the customer's own accounts.
  - Each account section keeps its own verification code.
- **Activity report (ST-04):** `from` and `to` are dates forming `[from, to)` in `BANK_TIMEZONE`.
  - Rules: `from < to`, at most 366 days, and `to` no later than today's business date; otherwise 400.
  - The report is computed from the ledger in one `REPEATABLE READ` transaction with the §13.3 checks.
  - More than `EXPORT_MAX_ROWS` lines → 422 `EXPORT_TOO_LARGE`.
  - The report is not official: `official: false`, it has no verification code or hash, and the PDF is labelled "Activity report — not an official statement".
- **Annual summary (ST-10):** `year` must be a completed calendar year in `BANK_TIMEZONE`, else 400.
  - It is distinct from the official `ANNUAL` statement (ST-01). It is a non-official overview across accounts, with no lines.
  - It is composed from that year's monthly statements, per account: the full figures, including the ST-05 breakdown (interest and fees included), plus monthly rows and totals across accounts.
  - A missing expected month, or no statements at all, → 404 `STATEMENT_NOT_FOUND`.
  - The summary is labelled "Annual summary — not a tax document".
- **PDFs (ST-02 download, ST-03 preview):** PDFBox under the ADR-009 limits, font and render bound; a limit breach → 422 `EXPORT_TOO_LARGE` before any bytes are sent.
  - `disposition=inline|attachment` (default `attachment`; any other value → 400) sets `Content-Disposition`.
  - Headers on every PDF: `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`, `Content-Security-Policy: sandbox`.
  - File names: `statement-{period}.pdf` (for example `statement-2026-11.pdf`, `statement-2026-Q3.pdf`, `statement-2025.pdf`), `consolidated-statement-{period}.pdf`, `activity-report-{from}-{to}.pdf`, `annual-summary-{YYYY}.pdf`. They never contain names or IDs.
- **Verify (ST-09):** public, with no customer ID. `verificationCode` must match `^SV-[0-9A-HJKMNP-TV-Z]{16}$`, else 400.
  - It returns `status: VALID`, period type, period, dates, timezone, revision, `issuedAt`, masked account (`••••d17a`), currency, figures (with the breakdown), `lineCount` and `contentSha256`.
  - It never returns customer or account IDs, names, email, nickname or lines.
  - Responses carry `Cache-Control: no-store`.

### 13.6 Delivery preference and notifications
- **Delivery preference (ST-07).** There is one preference per customer: `ELECTRONIC` or `PAPER`, default `PAPER`.
  - Changes are appended to a history table that is never updated or deleted.
- **Switching to `ELECTRONIC`.** The request requires `consent: true` and `disclosureVersion` equal to the current server disclosure (`E-DELIVERY-2026-12`), else 400 `VALIDATION_ERROR`.
  - It records `consentedAt` and `disclosureVersion`.
  - It is effective from `changedAt`: statements issued after that use it.
- **Switching to `PAPER`.** This records the withdrawal of consent.
- **Unchanged value.** A `PUT` with the current value returns 200 and adds no history entry.
- **Paper delivery is simulated.** Nothing is mailed. All statements remain viewable online.
- **Notifications (ST-06)** are in-app only: no email, SMS, push or attachments.
  - A `STATEMENT_AVAILABLE` notification is created in the statement's transaction when both hold: the preference at issue time is `ELECTRONIC`, and the statement is for the most recent closed period of its type. Backfilled statements create no notifications.
  - Text names the period (month, quarter or year) and the account nickname with its masked number. It never includes amounts or balances.
  - The list returns the 50 most recent notifications, newest first, plus `unreadCount`.
  - Marking a notification read is idempotent.

### 13.7 Pages
- **Statements** `/customers/:customerId/statements`: account, period type (Monthly / Quarterly / Annual) and year filters.
  - Rows show the period type and period, account (nickname + masked), opening and closing balances, credits, debits, and issue date, with View, Preview PDF and Download PDF actions.
  - Each row offers "All accounts" (consolidated for that period).
  - The empty state explains when statements appear ("shortly after month end") and that history starts at `retentionStartMonth`.
  - A 410 says the statement is outside the online retention period and to contact the bank. A 404 for a closed period says "not available yet".
- **Statement detail** `/customers/:customerId/statements/:statementId`: an accessible HTML preview with:
  - the header and the reconciliation box (opening, deposits, withdrawals, interest, fees, adjustments, then opening + credits − debits = closing);
  - the lines table with a running balance, and reversed lines labelled in text;
  - the note "Pending transactions are not included";
  - the verification code and SHA-256, with the note "anyone with this code can see this statement's totals";
  - Preview PDF (inline in a new tab) and Download PDF.
- **Consolidated** `/customers/:customerId/consolidated-statements/:period`: per-account sections and totals, the note about internal transfers, and PDF actions.
- **Reports** `/customers/:customerId/reports`:
  - **Custom range** tab: account multi-select and date pickers. It shows the figures and lines with a visible "Not an official statement" label. `EXPORT_TOO_LARGE` tells the user to shorten the range.
  - **Annual summary** tab: year select, per-account and total figures, interest and fees, and the monthly table.
- **Statement delivery** `/customers/:customerId/settings/statements`: shows the current setting and the disclosure text.
  - Switching to Electronic requires ticking a consent checkbox and then a confirmation step.
  - It shows the change history (date, setting, consent version).
- **Notifications:** a header bell with the unread count (text, not colour only) and a list linking to the statement. Opening a notification marks it read. Data is fetched on navigation and every 60 s while visible.
- **Verify** `/verify` and `/verify/:code` (public): code input, then the disclosed figures with "Compare these with your document". Invalid and expired codes show distinct messages.
- All pages follow the §7 states and design system. Amounts use tabular mono. No financial values appear in error banners.
