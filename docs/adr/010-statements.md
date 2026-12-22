# ADR-010: Bank statements, reconciliation, and statement documents

- Status: Accepted
- Date: 2026-12-21
- Issue: #106 (epic #104)

## Context and Problem Statement

Epic #104 asks for:

- statement history (monthly, quarterly and annual) within retention (ST-01);
- PDF download (ST-02);
- preview without download (ST-03);
- custom-range reports (ST-04);
- reconciliation figures: opening and closing balances, deposits, withdrawals,
  interest and fees (ST-05);
- in-app availability notifications (ST-06);
- paperless preferences (ST-07);
- consolidated multi-account statements (ST-08);
- a verification code printed on each statement (ST-09);
- an annual summary (ST-10).

Several existing decisions constrain the design:

- The ledger already gives us most of what a statement needs (ADR-007):
  - stored `POSTED` rows are immutable;
  - reversals are separate rows;
  - every posted row carries a gap-free, account-specific `posting_seq` and an
    exact `balance_after_cents`.
- Money is `long` cents (ADR-002).
- Customer UUIDs are bearer capabilities (ADR-006).
- PDFs are rendered with PDFBox under bounded resource limits (ADR-009).
- The Retail Banking profile (`specs/SPEC.md` §12.4 J2–J3, §12.5) sets further
  rules:
  - statement periods are half-open business-date ranges in a bank timezone;
  - an issued statement is immutable;
  - statements reconcile independently of pending activity;
  - a missing statement is never replaced by a fabricated one;
  - official statements are never issued for arbitrary ranges.

The contract is `specs/SPEC.md` §13 and `specs/openapi.yaml`. This ADR records
the decisions and the options that were rejected.

## Decision Drivers

- Exact, reproducible figures that reconcile against the ledger with no floating point.
- Statements never change after they are issued. Tampering, or a ledger that
  does not reconcile, must fail closed (§12.7.4).
- Generation must be idempotent and safe to rerun, and must backfill missed
  periods after downtime.
- No new infrastructure or dependencies for a single-container demo.
- Nothing financial may leak through notifications, public endpoints, file names or error messages.

## Decisions

### D1. Statement periods and timezone

**Options**
1. **Calendar months in a configurable bank timezone (`BANK_TIMEZONE`, default `UTC`), half-open `[start, end)`; membership by posting business date**
2. Calendar months in UTC only
3. Rolling cycles that start on each account's opening day

**Decision: option 1.**
- **Period length.** One period is one calendar month in `BANK_TIMEZONE` (an
  IANA zone ID, validated at startup).
  - `periodStartAt` is `periodStart.atStartOfDay(zone)`, which also handles
    zones where midnight is skipped.
  - `periodEndAt` is the same calculation for the first day of the next month.
- **Membership.** A row belongs to a period when its stored status is `POSTED`
  and `periodStartAt ≤ posted_at < periodEndAt`. Its *posting date* (business
  date) is `posted_at` converted to the bank zone.
  - Reversed originals and reversal rows are both included, because both are
    booked (ADR-007).
  - `PENDING`, `DECLINED` and `CANCELED` rows are never on a statement and
    never affect its totals (§12.4 J2).
- **Chaining.** A period always starts at the previous statement's
  `periodEndAt`. With a fixed bank timezone, periods never overlap or leave a
  gap, and `period` (`YYYY-MM`) advances with each calendar month.
- **Timezone lock.** `BANK_TIMEZONE` may change before the first statement is
  issued, but not afterwards, including across restarts or instances. The
  first issuance locks the singleton D4 timezone row and stores the configured
  IANA zone ID in the same transaction as the statement. Every issuance locks
  that row and checks the configured ID before generating a statement. A
  different ID fails closed: startup fails if the stored ID already differs;
  an instance that started before the first issuance stops generation and
  reports the `statements` health check unhealthy on a mismatch. The stored ID
  cannot be changed or cleared once set, even if a statement is out of retention.
  DST transitions within the same zone are not timezone changes.
- **First period.** An account's first period is the month that contains its
  `created_at` business date, with an opening balance of 0. Unless it is
  outside retention (D5), every month in which the account exists gets a
  statement, including months with no activity, so the opening/closing chain
  is unbroken.
- **Ordering rule on the posting path.** This tightens ADR-007. `posted_at` must
  be taken from `clock_timestamp()` **while the account row lock is held**, for
  example by returning it from the ADR-007 posting `UPDATE ... RETURNING`. That
  makes `posted_at` non-decreasing in `posting_seq` per account, so "posted
  before `periodEndAt`" and "posting sequence up to N" describe the same
  contiguous set of rows. Generation verifies this property (D3) and does not
  assume it.

**Trade-offs and rejected options**
- *UTC only* is simplest, but a 7 p.m. card payment in New York would land in
  the next month's statement. The profile requires a bank zone, and its fixtures
  use `America/New_York`. Defaulting to `UTC` keeps the demo predictable while
  keeping the behaviour configurable.
- *Rolling cycles* are what some card issuers use. They complicate consolidated
  and annual views (D8, D10), because each account would have different period
  boundaries. Rejected.
- Membership by `created_at` (the transaction date) was rejected. A card hold
  authorised on 31 October and captured on 2 November would appear on the
  October statement even though it was not booked then, and the statement's
  closing balance would differ from the ledger balance at period end.

**Consequences**
- Good: one rule decides membership, and it matches the ledger order.
- Good: Daylight saving time is handled by `java.time`. Statement tests run with `BANK_TIMEZONE=America/New_York` across a DST change.
- Bad: every posting path must set `posted_at` under the lock. The backend issue
  that implements statements must change the ADR-007 write path and add a
  regression test.
- Bad: changing the bank timezone after issuance requires a future migration
  and an explicit new decision; configuration alone cannot change it.

### D1a. Quarterly and annual statements (ST-01)

ST-01 requires monthly, quarterly and annual statement history. All three must
follow the same rules:

- the reconciliation invariant (D3);
- a content hash and verification code;
- immutability;
- retention (D5).

**Options**
1. **Materialise quarterly and annual snapshots from the stored monthly snapshots once all their months exist, and also check them against the ledger**
2. Generate quarterly and annual statements independently from the ledger, like monthly ones
3. Compose quarterly and annual views on read from the monthly snapshots, with nothing stored

**Decision: option 1.**
- **Period types.** `periodType` is `MONTHLY`, `QUARTERLY` or `ANNUAL`.
  - `period` is written `YYYY-MM`, `YYYY-Qn` or `YYYY`.
  - Quarters are January–March, April–June, July–September and October–December,
    in `BANK_TIMEZONE`. Years run January–December.
- **Building from monthly snapshots.** A quarterly or annual statement for an
  account is generated once **every constituent monthly statement exists**. The
  constituent months are those from the later of the account's first month and
  the period's first month, through the period's last month.
  - `periodStartAt` is the first constituent month's `periodStartAt`, and
    `periodEndAt` is the last one's `periodEndAt`. Monthly chaining (D1)
    therefore carries over unchanged.
  - The opening balance is the first month's opening and the closing balance is
    the last month's closing. Every other figure is a `long` sum of the
    constituent months' figures.
  - Lines are the constituent lines concatenated in `posting_seq` order and
    renumbered from 1. In the new snapshot, recompute each line's `reversed`
    flag from reversal links with `postedAt < periodEndAt` for the quarterly
    or annual period, leaving the stored monthly snapshots unchanged.
- **Same checks as a monthly statement.** Before insert, the derived statement
  passes **the same D3 checks against the ledger**:
  - the invariant;
  - closing equals the posted balance at `periodEndAt`;
  - contiguous `posting_seq` values and running balances.

  So a bug cannot make the monthly and quarterly figures diverge silently. A
  failed check writes nothing (fail closed).
- **Same treatment as a monthly statement.** Each quarterly or annual statement
  is its own immutable row:
  - with its own SHA-256 over the same canonical form, which also records
    `periodType`;
  - with its own verification code;
  - with the same `revision`;
  - under the same retention rule.
- **Partial periods.** A quarter or year in which the account opened covers only
  the months since opening (opening balance 0). The `periodStart` date shows
  this.

**Trade-offs and rejected options**
- *Independent ledger generation* repeats the D2/D3 pipeline for each period
  type, and could disagree with the monthly statements if one path has a bug.
  Building from monthly snapshots makes agreement hold by construction; the
  ledger cross-check catches anything else. Rejected.
- *Compose on read* gives no stable issued document. There would be no hash or
  verification code (ST-09) and no immutability guarantee beyond that of its
  parts, and every read would redo the aggregation. Rejected.

**Consequences**
- Good: one generation pipeline, and monthly, quarterly and annual figures always agree.
- Bad: lines are stored up to three times (monthly, quarterly, annual), roughly
  tripling the snapshot storage for lines. This is acceptable at demo volumes.
- Bad: a quarterly or annual statement waits for its last monthly statement.
  Because of the 60-minute job, it is typically issued in the same run as the
  final month.

### D2. Scheduled generation and idempotent backfill

**Options**
1. **In-process job: a Dropwizard `Managed` single-thread `ScheduledExecutorService`, PostgreSQL advisory lock, and a unique key**
2. Quartz or db-scheduler
3. External cron (host cron, Kubernetes CronJob) calling an admin task
4. Lazy generation on first read

**Decision: option 1.**
- **Schedule.** The job runs once at startup and then every 60 minutes.
- **Single runner.** Each run takes `pg_try_advisory_lock(<statement-job key>)`.
  If another instance already holds the lock, this instance skips the run.
- **Work per run.** For each account, the job generates **every missing closed
  period, oldest first**, from the later of the account's first period and the
  retention horizon (D5), up to the last period with `periodEndAt ≤ now()`. Each
  missing period is a backfill. Downtime, a fresh deploy or seeded back-dated
  data therefore all converge on the same set of statements.
- **Quarterly and annual statements.** After the monthly pass, the job
  materialises every missing closed quarterly and annual statement whose
  constituent monthly statements all exist (D1a). It uses the same
  per-statement transaction and checks as monthly statements.
- **Transaction per statement.** Each (account, period) is generated in **one
  database transaction**:
  1. `SELECT ... FROM accounts WHERE id = :id FOR SHARE`. This waits for any
     in-flight posting on that account. Because of the D1 ordering rule, every
     row with `posted_at < periodEndAt` is committed once the lock is acquired.
  2. Read the rows in the default `READ COMMITTED` isolation level.
  3. Run the D3 integrity checks.
  4. Insert the statement, its lines, and an optional notification (D9).
- **Idempotency.** It is enforced by the database, not by job bookkeeping: a
  unique index on `statements (account_id, period_type, period_key, revision)` and
  `INSERT ... ON CONFLICT DO NOTHING`. If the insert conflicts, the transaction
  rolls back and the period is skipped. Rerunning the job, or running it on two
  instances at once, produces exactly one statement per account and period.
- **Failure isolation.** A failure on one account is logged and counted, and the
  job moves on to the next account. The next run retries the failed account.

**Trade-offs and rejected options**
- *Quartz or db-scheduler* add a dependency, their own tables and clustering
  configuration. Their value, distributed triggers, is already covered here by
  the advisory lock plus the unique key. Rejected.
- *External cron* is a second moving part outside the single container
  (`docker compose up` must be enough). Rejected for the demo. A real bank would
  run generation in a statement service (§12.5); see §12.9.
- *Lazy generation* turns reads into writes. It adds latency to the first
  download, and the first reader could cause a statement to be generated before
  late postings commit. Rejected.

**Consequences**
- Good: no new dependency, idempotent by construction, self-healing after downtime.
- Bad: a statement can appear up to about 60 minutes after month end. The UI says "available shortly after month end".
- Bad: the `FOR SHARE` lock blocks postings on one account for the few milliseconds a generation takes.

### D3. Immutable snapshots, reconciliation figures, and integrity checks

**Options (what a statement is)**
1. **A data snapshot (header and lines copied at issue) with a SHA-256 content hash; the PDF is rendered from the snapshot**
2. The stored PDF bytes
3. No snapshot: recompute from the ledger on every read

**Decision: option 1.**

**Snapshot contents**
- The header copies the account nickname and customer name *as issued*, plus:
  - the period dates and instants, the timezone and the revision;
  - the reconciliation figures (below), line count, issue time and verification code.
- Each line copies the following fields from its transaction:
  - `transaction_id`, `reference`, `posting_seq`, `posted_at`, posting date and
    transaction date (`created_at`);
  - `type`, `direction` and `amount_cents`;
  - `description` (merchant name, else note, else the type label);
  - `balance_after_cents`, `reverses_transaction_id`, and `reversed`.
- `reversed` is true only if the reversing row was posted **before
  `periodEndAt`**. Lines show what was true at period end. A later reversal
  never rewrites an issued statement.

**Reconciliation figures (ST-05)**
All figures are `bigint` cents in SQL and `long` in Java.
- `opening_balance_cents`
- `total_credits_cents` and `total_debits_cents`: positive magnitudes summed
  from the lines by `direction`
- `credit_count` and `debit_count`
- `closing_balance_cents`
- ST-05 breakdown, as positive magnitudes by line `type`:
  - `deposits_cents`: `DEPOSIT` + `TRANSFER_IN`
  - `withdrawals_cents`: `WITHDRAWAL` + `TRANSFER_OUT` + `CARD_PAYMENT`
  - `interest_cents`: `INTEREST`
  - `fees_cents`: `FEE`
  - `credit_adjustments_cents` and `debit_adjustments_cents`: `REVERSAL` lines, by direction

**Invariants checked before insert**
These apply to every period type. If any check fails, nothing is written (fail closed).
1. `opening + credits − debits = closing`. Also
   `credits = deposits + interest + creditAdjustments` and
   `debits = withdrawals + fees + debitAdjustments`. Table `CHECK` constraints
   enforce all three as well.
2. `closing` equals the posted balance at period end, `Σ signedAmount` of the
   account's stored-`POSTED` rows with `posted_at < periodEndAt`. It also
   equals the `balance_after_cents` of the last row up to that point, or the
   opening balance when the period has no lines.
3. `opening` equals the closing balance of the previous statement **of the same
   period type**, when one exists. It also equals the posted balance at
   `periodStartAt`.
4. The period's lines have contiguous `posting_seq` values that continue the
   previous period's. `posted_at` is non-decreasing along `posting_seq`, and
   each line's `balance_after` equals the previous balance plus its
   `signedAmount`.

**Failure handling.** If a check fails:
- no statement is written, and no fabricated statement is ever produced;
- an `ERROR` log line names the account ID and period only, never amounts;
- the `statements.integrity_failures` metric is incremented;
- the admin health check `statements` (port 8081) reports unhealthy until a run
  completes without failures.

The API keeps returning 404 `STATEMENT_NOT_FOUND` for that period, and the UI
says the statement is not available yet.

**Immutability.**
- `BEFORE UPDATE OR DELETE` triggers on `statements` and `statement_lines` raise
  an exception, so not even a bug can modify an issued statement.
- `revision` is always 1 in the demo. Ledger rows are immutable and there is no
  correction workflow. The column, and the `revision` part of the unique key,
  reserve the profile's "corrections issue a new revision" rule (§12.5) for a
  later ADR.

**Content hash**
- SHA-256 (JDK `MessageDigest`) over the **RFC 8785 (JCS) canonical JSON** of
  the snapshot. The snapshot includes `schemaVersion: "statement-v1"` and every
  header and line field except the hash itself.
- In the canonical form, amounts are **decimal strings of integer cents**, for
  example `"12550"`, so a `long` never passes through an IEEE-754 number.
  Instants use `yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'`, which matches PostgreSQL's
  microsecond precision.
- Because the document contains only strings and small integer counts, JCS
  reduces to sorted keys, no insignificant whitespace and UTF-8. Jackson already
  produces this (`ORDER_MAP_ENTRIES_BY_KEYS`, `SORT_PROPERTIES_ALPHABETICALLY`).
  No new library is needed.
- The hash is stored as lowercase hex (`content_sha256`). It is **recomputed on
  every read** of the statement (JSON, PDF, verify). A mismatch returns 500
  `INTERNAL_ERROR` and raises the same alert as an integrity failure. The
  customer never receives content that fails its own hash.

**Trade-offs and rejected options**
- *Stored PDF bytes* give byte-for-byte reproducibility. However, they cost about
  50 KB per account per month, cannot feed the accessible HTML preview, the
  consolidated statement or the annual summary without parsing PDFs, and make
  the hash depend on PDFBox internals. Rejected. What is official is the
  snapshot; the PDF is its rendering.
- *Recompute on read* cannot guarantee that the statement is the one that was
  issued (§12.5). It would also expose later display changes, for example
  enriched merchant names, as silent edits. Rejected.
- *Hashing the PDF bytes* was rejected for the same reason: a library upgrade
  would invalidate every hash.

**Consequences**
- Good: figures are exact, cheap to read, and checked at write time and on every read.
- Good: an issued statement is immutable at the database level.
- Bad: lines duplicate ledger data, roughly the size of the account's posted rows. This is acceptable.
- Bad: the PDF bytes of one statement may differ between releases. Its content and hash do not.

### D4. Schema (one Flyway migration)

```sql
CREATE TABLE statement_timezone (
  singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
  timezone text
);
INSERT INTO statement_timezone (singleton, timezone) VALUES (true, NULL);

CREATE TABLE statements (
  id uuid PRIMARY KEY,
  account_id uuid NOT NULL REFERENCES accounts (id),
  customer_id uuid NOT NULL REFERENCES customers (id),
  period_type text NOT NULL CHECK (period_type IN ('MONTHLY','QUARTERLY','ANNUAL')),
  period_key text NOT NULL,                   -- 'YYYY-MM' | 'YYYY-Qn' | 'YYYY'
  period_first_month date NOT NULL,           -- first day of the first calendar month covered (retention, sorting)
  period_start date NOT NULL, period_end date NOT NULL,          -- [start, end) business dates
  period_start_at timestamptz NOT NULL, period_end_at timestamptz NOT NULL,
  timezone text NOT NULL,
  revision int NOT NULL DEFAULT 1 CHECK (revision = 1),
  account_name text NOT NULL, customer_name text NOT NULL,       -- as issued
  opening_balance_cents bigint NOT NULL CHECK (opening_balance_cents >= 0),
  total_credits_cents bigint NOT NULL CHECK (total_credits_cents >= 0),
  total_debits_cents bigint NOT NULL CHECK (total_debits_cents >= 0),
  closing_balance_cents bigint NOT NULL CHECK (closing_balance_cents >= 0),
  deposits_cents bigint NOT NULL CHECK (deposits_cents >= 0),
  withdrawals_cents bigint NOT NULL CHECK (withdrawals_cents >= 0),
  interest_cents bigint NOT NULL CHECK (interest_cents >= 0),
  fees_cents bigint NOT NULL CHECK (fees_cents >= 0),
  credit_adjustments_cents bigint NOT NULL CHECK (credit_adjustments_cents >= 0),
  debit_adjustments_cents bigint NOT NULL CHECK (debit_adjustments_cents >= 0),
  credit_count int NOT NULL, debit_count int NOT NULL, line_count int NOT NULL,
  issued_at timestamptz NOT NULL,
  verification_code text NOT NULL,
  content_sha256 char(64) NOT NULL,
  CONSTRAINT chk_reconciles CHECK (
    opening_balance_cents + total_credits_cents - total_debits_cents = closing_balance_cents),
  CONSTRAINT chk_credit_breakdown CHECK (
    deposits_cents + interest_cents + credit_adjustments_cents = total_credits_cents),
  CONSTRAINT chk_debit_breakdown CHECK (
    withdrawals_cents + fees_cents + debit_adjustments_cents = total_debits_cents),
  CONSTRAINT chk_counts CHECK (credit_count + debit_count = line_count),
  CONSTRAINT chk_period CHECK (period_start_at < period_end_at)
);
CREATE UNIQUE INDEX idx_statements_account_period ON statements (account_id, period_type, period_key, revision);
CREATE UNIQUE INDEX idx_statements_verification ON statements (verification_code);
CREATE INDEX idx_statements_customer_period ON statements (customer_id, period_end_at DESC);

CREATE TABLE statement_lines (
  statement_id uuid NOT NULL REFERENCES statements (id),
  line_number int NOT NULL,
  transaction_id uuid NOT NULL REFERENCES transactions (id),
  reference text NOT NULL, posting_seq bigint NOT NULL,
  posted_at timestamptz NOT NULL, posting_date date NOT NULL, transaction_date timestamptz NOT NULL,
  type text NOT NULL, direction text NOT NULL, amount_cents bigint NOT NULL CHECK (amount_cents > 0),
  description text NOT NULL, balance_after_cents bigint NOT NULL,
  reverses_transaction_id uuid, reversed boolean NOT NULL,
  PRIMARY KEY (statement_id, line_number)
);

-- Generation range scans
CREATE INDEX idx_tx_account_posted ON transactions (account_id, posted_at) WHERE status = 'POSTED';
```

The schema also adds the D9 tables and the immutability triggers on both
statement tables. A trigger prevents deletion of the singleton timezone row
and changes to its timezone once set (D1). `customer_id` is copied from the
account at issue time; ADR-006 accounts never change owner. Overflow in `bigint`
arithmetic raises an error rather than wrapping (ADR-002).

### D5. Retention and out-of-retention behaviour

**Options**
1. **Fixed customer access window `STATEMENT_RETENTION_MONTHS` (default 84); rows kept but not served; 410 `STATEMENT_OUTSIDE_RETENTION`**
2. Physically purge statements older than the window
3. No retention: everything forever

**Decision: option 1.**
- **The horizon.** `horizonMonth = current month in BANK_TIMEZONE − STATEMENT_RETENTION_MONTHS`.
  - A statement of any type is *within retention* if `period_first_month ≥
    horizonMonth`. With the default of 84, the customer sees the most recent 84
    closed months (7 years). A quarterly or annual statement is therefore
    available only when every month it covers is within retention.
  - Valid values are 1–1200. Anything else fails startup.
- **Out-of-retention requests return 410 `STATEMENT_OUTSIDE_RETENTION`.** This
  covers:
  - a statement, its PDF, or its verification;
  - a consolidated period;
  - a custom report whose `from` is before the first day of `horizonMonth`;
  - an annual summary whose January is before `horizonMonth`.
- **Ownership is checked first.** Another customer's out-of-retention statement
  returns the same 404 as a missing one (ADR-006).
- **Listing.** The list endpoint omits out-of-retention statements and returns
  `retentionStartMonth`, so the UI can explain why history starts where it does
  (§12.4 J3).
- **Generation.** The job never generates periods before the horizon, and it
  generates a quarterly or annual statement only when all of its months are
  within the horizon. For an account older than the horizon, the first generated
  monthly period's opening balance comes from the ledger (D3 invariant 2). It is
  not checked against a previous statement.

**Trade-offs and rejected options**
- *Purging* is what retention often means. However, deleting records is a
  regulatory, bank-policy decision (§12.8 open decision "historical lookback
  and retention"), and it would need an exception in the immutability trigger.
  Rejected for now and tracked as a follow-up. Lowering the variable therefore
  hides statements without destroying them, and raising it brings them back.
- *No retention* fails the requirement and makes every old period servable indefinitely.
- *404 instead of 410* would make an expired statement indistinguishable from
  one that never existed. The UI must tell the customer to contact the bank
  instead (J3). 410 Gone states exactly that the resource existed but is no
  longer available.

**Consequences**
- Good: one variable, consistently applied to statements, reports, summaries and verification.
- Bad: storage grows without bound until a purge policy exists.

### D6. PDF rendering, preview and download

**Options**
1. **Reuse PDFBox 3.0.8 and the ADR-009 limits, font and bounded renderer; render on demand from the snapshot; `disposition=inline|attachment`**
2. Render HTML to PDF (OpenHTMLtoPDF, Flying Saucer)
3. Client-side PDF (jsPDF in the browser)

**Decision: option 1.**
- **No new dependency.** The library and version are exactly as pinned and
  checked in ADR-009 (`org.apache.pdfbox:pdfbox` 3.0.8, Apache-2.0).
- **Shared limits.** Statement, consolidated, report and annual-summary PDFs use:
  - ADR-009's text, page and document-size limits: 4,096 bytes per value, a
    16,384-byte header, 500 pages and 16 MiB;
  - its bundled Inter font, file-backed scratch storage, and render bound of one
    at a time per instance.
  
  A limit breach returns 422 `EXPORT_TOO_LARGE` before any bytes are sent. The
  JSON view of a statement is always available, so the official figures are
  never unavailable because of a PDF limit. At 40 lines per page, the 500-page
  limit allows about 20,000 statement lines per month.
- **Layout.** A4 portrait. The header shows:
  - "Bank in a Box (demo)";
  - "Account statement", followed by "Monthly", "Quarterly" or "Annual";
  - the customer name and account nickname with the masked number (`••••d17a`, as in ADR-009);
  - the period as dates, the timezone, the issue date and the revision.

  A summary box follows: opening balance, deposits, interest, credit
  adjustments, total credits (count), withdrawals, fees, debit adjustments,
  total debits (count), closing balance, and the line "Opening + credits −
  debits = closing" (ST-05).

  The lines table has these columns: posting date, transaction date,
  description, reference, debit, credit, balance. Reversed lines are labelled
  "Reversed" in text.

  Every page has a footer with:
  - "Page X of Y";
  - the verification code (D7) and the full SHA-256;
  - "Verify at /verify";
  - "Pending transactions are not included";
  - "Demo bank, synthetic data".
- **Money and labels.** Amounts are formatted from `long` cents as in ADR-009.
  Non-official documents carry their own label in the header:
  - "Activity report — not an official statement" (D8);
  - "Annual summary — not a tax document" (D10).
- **Inline preview or download (ST-03, ST-02).** `?disposition=inline` sends
  `Content-Disposition: inline` so the browser can show a preview without
  saving the file; the HTML preview needs no PDF at all. The default is
  `attachment`, a download. Both also send `Cache-Control: no-store`,
  `X-Content-Type-Options: nosniff` and `Content-Security-Policy: sandbox`.
- **File names** carry no personal data or IDs: `statement-{period}.pdf` (for
  example `statement-2026-11.pdf`, `statement-2026-Q3.pdf`,
  `statement-2025.pdf`), `consolidated-statement-{period}.pdf`,
  `activity-report-{from}-{to}.pdf` and `annual-summary-{YYYY}.pdf`.
- **Accessibility.** The **accessible preview is the HTML page** built from the
  JSON (§12.6). The PDF sets a title and language. Tagged PDF remains the
  ADR-009 follow-up.

**Trade-offs and rejected options**
- *HTML-to-PDF* gives nicer templates, but adds a dependency with a large
  transitive set, plus CSS-driven layout whose page count cannot be bounded
  before rendering. Rejected.
- *Client-side PDF* would make the official document depend on the browser and
  would bypass server-side limits and hashing. Rejected.

**Consequences**
- Good: one PDF code path and one set of limits for every document.
- Bad: portrait layout code is separate from the landscape export layout.

### D7. Verification code and public verify endpoint (ST-09)

**Options**
1. **Random 80-bit code printed on the PDF; public `GET /api/statements/verify/{code}` discloses the summary figures and the hash only**
2. Digital signature (PAdES) on the PDF
3. Verify endpoint that discloses nothing beyond valid or invalid
4. Verify endpoint that returns the full statement

**Decision: option 1.**
- **Code.** `SV-` plus 16 Crockford base32 characters (80 bits from
  `SecureRandom`), for example `SV-4F7K2M9QX4TD8HNB`. It is unique (indexed;
  regenerated on collision) and printed on every page footer.
- **Endpoint.** `GET /api/statements/verify/{verificationCode}` requires no
  customer ID. The code must be uppercase and match
  `^SV-[0-9A-HJKMNP-TV-Z]{16}$`; the UI uppercases input. A malformed code
  returns 400.
  - Unknown code: 404 `STATEMENT_NOT_FOUND`.
  - Out of retention: 410 `STATEMENT_OUTSIDE_RETENTION`.
- **What it may disclose.** Only what the holder of the document already has, so a
  recipient (for example a landlord) can compare it with the paper in front of them:
  - `status: VALID`, the period type, period, dates, timezone and revision, and the issue time;
  - the masked account number and the currency;
  - opening, credits, debits and closing balances, and the line count;
  - the SHA-256.
- **What it never discloses:** customer or account UUIDs, customer name or email,
  account nickname, transaction lines or any other statement. The response sends
  `Cache-Control: no-store`.

**Trade-offs and rejected options**
- *PAdES signatures* are the gold standard. They need a signing key, a
  certificate chain and key management, which is out of scope for a demo with
  no secret store. Rejected; this is a candidate for the production profile.
- *Valid or invalid only* is useless against an edited PDF that keeps a genuine
  code: the forger changes the figures, and the endpoint still says "valid".
  Rejected.
- *Full statement* gives anyone holding the code every transaction. Rejected.
- The code must be unguessable because the endpoint is public. 80 random bits
  make enumeration infeasible, even without the rate limiting the demo lacks
  (follow-up issue).

**Consequences**
- Good: forgery of the figures is detectable without exposing more than the document already shows.
- Bad: anyone who sees the code can see the summary figures. The UI says so when showing the code.

### D8. Consolidated statements (ST-08) and custom-range reports (ST-04)

**Consolidated: options**
1. **Composed on read from the customer's immutable per-account statements for one `period`**
2. A separate stored consolidated snapshot

**Decision: option 1.**
- `GET /api/customers/{customerId}/consolidated-statements/{period}` (JSON) and `/pdf`.
  `period` is `YYYY-MM`, `YYYY-Qn` or `YYYY`; its format selects the period type,
  so consolidated statements exist for monthly, quarterly and annual periods.
- **Included accounts.** Every account of the customer that existed before that
  period's end is included.
  - If any of their statements is missing (not generated yet or failed integrity),
    the request returns 404 `STATEMENT_NOT_FOUND`. A partial statement is never
    shown as complete.
  - A period that has not closed yet returns 400.
- **Totals.** Totals are `long` sums of the per-account figures, so the invariant
  holds for the totals too. They include transfers between the customer's own
  accounts, which the document says.
- **Verification.** Each account section shows its own verification code. The
  consolidated document has no code of its own, because it is not a new issued
  artefact.

Rejected: *a stored consolidated snapshot*. It duplicates data, and it would need
its own generation and hash, with no added guarantee: the parts are already
immutable and hashed.

**Custom-range reports: options**
1. **An on-demand, explicitly non-official activity report over whole business dates, computed from the ledger**
2. Issue official statements for arbitrary ranges

**Decision: option 1.**
- `GET /api/customers/{customerId}/reports/activity?from&to&account_id*` (JSON) and `/pdf`.
- **Range.** `from` and `to` are business **dates** forming `[from, to)` in
  `BANK_TIMEZONE`.
  - `to` must be no later than today's business date, so only completed days are
    included.
  - `from < to` and the span is at most 366 days; otherwise the request returns 400.
  - A `from` before the retention horizon returns 410.
- **Contents.** The same figures and lines as a statement, computed in one
  `REPEATABLE READ` read-only transaction with the D3 integrity checks. A failed
  check returns 500 (fail closed).
- **Row cap.** More than `EXPORT_MAX_ROWS` lines in total returns 422
  `EXPORT_TOO_LARGE`.
- **Labelling.** The response has `official: false`, and the PDF says "Activity
  report — not an official statement". There is no verification code and no hash.

Rejected: *official statements for arbitrary ranges*. The profile excludes them
(§12.3), and they would multiply the snapshots that must be kept immutable.

**Consequences**
- Good: ST-04 and ST-08 add no tables.
- Bad: reports reflect the ledger at request time. Two downloads of the same
  range are equal only because booked rows are immutable.

### D9. Delivery preference (ST-07) and in-app notifications (ST-06)

**Delivery preference: options**
1. **One preference per customer, `ELECTRONIC|PAPER`, default `PAPER`; affirmative consent with timestamp and disclosure version; append-only change history**
2. A preference per account
3. Default `ELECTRONIC` (opt-out)

**Decision: option 1.**

Changes are stored in an append-only table, `statement_delivery_changes`, with
these columns: `id`, `customer_id`, `delivery`, `consented_at`,
`disclosure_version` and `changed_at`. An immutability trigger rejects updates
and deletes. The current preference is the latest row; a customer with no rows
is on `PAPER`.

- **Switching to `ELECTRONIC`.** The request requires `consent: true` and the
  current `disclosureVersion`. The server defines the disclosure version and
  text; the demo's is `E-DELIVERY-2026-12`. Without both, the request returns
  400.
  - The new row records `consented_at` and `disclosure_version`.
  - The change takes effect at `changed_at`. Statements issued after that time
    use the new preference.
- **Switching to `PAPER`.** This records a withdrawal of consent; no consent
  fields are needed.
- **Unchanged.** A `PUT` with the current value returns 200 without a new row, so
  retries are safe. Writes lock the customer row `FOR UPDATE`.
- **Paper delivery is simulated.** Nothing is mailed. All statements stay
  viewable online whatever the preference.

**Trade-offs and rejected options**
- *Per-account preferences* are more flexible, but they multiply consent records
  and UI for no demo benefit. They can be added later by adding `account_id` to
  the history table.
- *Opt-out electronic delivery* conflicts with affirmative-consent practice for
  electronic disclosures. Bank policy is still open (§12.8 "paperless consent
  and effective dates"). Rejected.

**Notifications: options**
1. **In-app only: a `notifications` table read by the UI**
2. Email (SMTP)
3. Web push or SMS

**Decision: option 1.**
- **When.** A `STATEMENT_AVAILABLE` notification is inserted **in the same
  transaction as the statement** when both of these hold:
  - the customer's preference at issue time is `ELECTRONIC`;
  - the statement is for the most recent closed period of its type. Backfilled
    history does not flood the inbox.
- **Wording.** For example: "Your November 2026 statement for Everyday ••••d17a
  is available." It contains no balances, amounts, attachments or links outside
  the app (§12.4 J5).
- **Endpoints.** The API can list notifications newest first, with an unread
  count, capped at the 50 most recent, and mark one read. Marking read is
  idempotent and returns the notification.

**Trade-offs and rejected options**
- *Email* needs SMTP credentials (secrets), sends personal data outside the
  system, and creates a delivery-failure state machine. Rejected.
- *Web push or SMS* need VAPID keys or a provider account. Rejected.
- In-app polling is enough: the UI fetches on navigation and every 60 seconds
  while visible.

**Consequences**
- Good: consent is auditable, append-only and transactional with nothing outside the database.
- Bad: customers learn about statements only when they open the app.

### D10. Annual summary (ST-10)

The annual summary is not the same thing as the official `ANNUAL` statement
(D1a). The annual statement is one account's issued, verifiable document, with
every line for the year. The annual summary is a non-official overview across
accounts, broken down month by month and with no lines, meant for budgeting and
tax preparation.

**Options**
1. **Composed on read from the year's 12 (or fewer) immutable monthly statements**
2. Computed from the ledger like a custom report
3. Reuse the `ANNUAL` statements only

**Decision: option 1.**
- `GET /api/customers/{customerId}/annual-summaries/{year}?account_id*` (JSON) and `/pdf`.
- **Which years.** Only completed calendar years in `BANK_TIMEZONE` are allowed.
  The current or a future year returns 400.
- **Per account,** for each customer account selected by `account_id` (all accounts when omitted) and created before the year's end in `BANK_TIMEZONE`, require every monthly statement from the later of January and the account's first month through December, then return:
  - the D3 figures, including the ST-05 breakdown (deposits, withdrawals,
    interest, fees, adjustments). These equal the account's `ANNUAL` statement
    figures by construction (D1a).
  - a month-by-month table with each `statementId` and its figures.
- **Totals.** Totals across accounts are given in the same shape.
- **Missing statements.** If a month that should exist (after the account opened)
  is missing, the request returns 404 `STATEMENT_NOT_FOUND`. A year with no
  statements returns the same.
- **Retention.** A January before the retention horizon returns 410.
- **Labelling.** The summary is labelled "Annual summary — not a tax document".

Rejected:
- *Ledger recomputation*: the summary could disagree with the issued statements it summarises.
- *Annual statements only*: they have no monthly breakdown, and a summary needs
  a statement for every account before it can show anything.

**Consequences**
- Good: the annual figures always agree with the statements a customer already has.
- Bad: the annual summary inherits any missing month as a 404 until the job fills it.

## Consequences (overall)

- Good: statements reuse the ledger guarantees of ADR-007. They add only snapshot
  tables, append-only preference history, notifications and one scheduled job.
  There are no new dependencies.
- Good: statement figures reconcile exactly, are checked at issue time and on
  every read, and fail closed.
- Bad: the posting path must assign `posted_at` under the account lock (D1).
- Bad: the verify endpoint is public and unauthenticated. It is safe only
  because codes are unguessable and disclose only document-level figures.
- Follow-ups, each a separate issue:
  - rate limiting for the public verify endpoint;
  - a physical purge policy for out-of-retention data;
  - a statement revision and correction workflow;
  - tagged (accessible) PDF;
  - a download audit log (already in §12.9).

## Requirement coverage

| Requirement | Where |
|---|---|
| ST-01 statement history (monthly, quarterly, annual) within retention | D1, D1a, D2, D5; SPEC §13.1–§13.2, §13.4 |
| ST-02 PDF download | D6 (`disposition=attachment`); SPEC §13.5 |
| ST-03 preview without download | D6 (accessible HTML preview from JSON; `disposition=inline`); SPEC §13.7 |
| ST-04 custom-range report | D8 |
| ST-05 reconciliation: opening, closing, deposits, withdrawals, interest, fees | D3; SPEC §6 rule 10, §13.3 |
| ST-06 in-app notifications | D9 |
| ST-07 paperless preference with consent and history | D9 |
| ST-08 consolidated statement | D8 |
| ST-09 verification code and public verify | D7 |
| ST-10 annual summary | D10 |
