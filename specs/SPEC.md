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

Dropwizard admin port (8081) also exposes `/healthcheck`; the DB health check must be registered there.

### Error contract
Every error: `{"error": "human message", "code": "ERROR_CODE"}`

| Situation | HTTP | code |
|---|---|---|
| Bad/missing field, amount ≤ 0, >2 decimals, bad filter/enum/instant/format | 400 | `VALIDATION_ERROR` |
| Account not found, or not owned by the customer in the path | 404 | `ACCOUNT_NOT_FOUND` |
| Customer not found | 404 | `CUSTOMER_NOT_FOUND` |
| Transaction not found, or not owned by the customer | 404 | `TRANSACTION_NOT_FOUND` |
| Dispute not found, or not owned by the customer | 404 | `DISPUTE_NOT_FOUND` |
| Duplicate email | 409 | `EMAIL_ALREADY_EXISTS` |
| Transaction already has an open dispute | 409 | `DISPUTE_ALREADY_OPEN` |
| Withdraw/transfer > available balance | 422 | `INSUFFICIENT_FUNDS` |
| Transaction not eligible for a dispute (§11.4) | 422 | `DISPUTE_NOT_ALLOWED` |
| Export exceeds `EXPORT_MAX_ROWS` or a PDF resource limit | 422 | `EXPORT_TOO_LARGE` |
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
9. Transaction rules in §11.2, dispute rules in §11.4, search semantics in §11.3 (ADR-008), export rules in §11.6 (ADR-009).

## 7. Frontend
Pages: **Home** (search by account ID or create), **Account Dashboard**, **Create Account modal**, plus the transaction pages:

- **Customer overview** `/customers/:customerId`: account cards (nickname, masked ID, balance and available balance), "Open account", link to the explorer.
- **Transactions explorer** `/customers/:customerId/transactions`: search box (`q`), filters (account, date range, amount range, category, type, status), sort, page controls, Export menu (CSV/XLSX/PDF). Filters live in the URL query string so views are shareable and survive refresh. Pending rows are labelled "Pending" in text (not colour alone) and show no running balance; declined/canceled rows are muted with a text label.
- **Transaction detail drawer**: all §11.1 fields; unknown fields shown as "Not available", never invented; reversal relationship linked; "Report a problem" opens the dispute modal when eligible, otherwise explains why not.
- **Dispute modal**: reason select, optional narrative (≤ 1,000 chars), review step, explicit submit; receipt shows the dispute reference and status. Copy must not promise a refund or a timeline.
- **Disputes list** `/customers/:customerId/disputes`: reference, transaction, status, dates.
- States: loading skeleton with an announced state; distinct empty ("No transactions yet"), no-matches ("No transactions match these filters") and error states; filters preserved on recoverable errors; `EXPORT_TOO_LARGE` tells the user to narrow filters.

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

This section is a **target profile**, not the current demo contract. §1–§11 describe what the demo builds; where they differ from this section, the demo behaviour is listed in §12.9. Until the open decisions in §12.8 are resolved by the bank, anything built for this profile uses **synthetic adapters only**. Statement API, model and ADR detail belong to #106 (ADR-010) and must satisfy §12.4 J2–J3 and §12.5.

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
