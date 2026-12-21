# ADR-007: Transaction lifecycle, running balance, and holds

- Status: Accepted
- Date: 2026-12-21
- Issue: #105 (epic #103)

## Context and Problem Statement

A transaction today is an immutable, always-booked row: `type`, positive
`amount_cents`, `note`, `created_at`. TX-02 to TX-04 need a status, a
human-readable reference, payment method, merchant data, a category and a
running balance. Card payments need pending authorisations (holds) that reduce
what the customer can spend before they post. The Retail Banking profile
(`specs/SPEC.md` §12.5) adds constraints this design should respect wherever
the demo can: booked entries are immutable, reversals are separate records, a
pending authorisation is never summed with its posting, and running balance
follows ledger posting order rather than display order.

## Considered Options

**A. Pending to posted**
- A1. Capture **in place**: the authorisation row moves `PENDING → POSTED`.
- A2. Insert a separate posting row linked to the authorisation.

**B. Reversal**
- B1. A **compensating `REVERSAL` row** referencing the original. The original row is never updated.
- B2. Change the original row's stored status to `REVERSED` and remove it from the balance.

**C. Running balance**
- C1. **`balance_after_cents` written at posting time** in the same database transaction as the balance update.
- C2. Compute it on read with a window function.

## Decision

Chosen: **A1, B1, C1**.

### Statuses

| Status | Stored? | Meaning | Affects `balance` | Affects `available_balance` | Running balance |
|---|---|---|---|---|---|
| `PENDING` | yes | Card authorisation hold, not booked | no | yes (debit hold) | none |
| `POSTED` | yes | Booked | yes | yes | yes |
| `DECLINED` | yes | Authorisation refused (for example insufficient available funds); terminal; kept for history | no | no | none |
| `CANCELED` | yes | Hold expired or released without posting; terminal | no | no (hold released) | none |
| `REVERSED` | **derived** | A stored `POSTED` row that a `REVERSAL` row references | yes (still booked) | yes | yes |

Transitions: `PENDING → POSTED | CANCELED`. `DECLINED` and `POSTED` are
created directly. A stored `POSTED` row never changes status, amount or balance
fields. The API reports it as `REVERSED` once a reversal exists. No row is ever
deleted.

`CANCELED` is not in the issue's original list. It is added because a hold that
expires is neither declined nor posted, and the Retail profile names it. Without
it, expired holds would be mislabelled `DECLINED`.

### Invariant (restated; replaces SPEC §6 rule 7)

> `accounts.balance_cents = Σ signedAmount of the account's rows with stored status POSTED`

Where `signedAmount = +amount_cents` for `CREDIT` and `-amount_cents` for `DEBIT`.
Because reversed originals stay stored as `POSTED` and the reversal is its own
`POSTED` row, both stay in booked totals and net to zero. Also:

> `accounts.held_cents = Σ amount_cents of the account's PENDING rows`
>
> `available_balance_cents = balance_cents − held_cents`

`available_balance` is stored and enforced by the database, not derived from
what a page of history shows.

### Schema changes (one migration)

```sql
ALTER TABLE accounts
  ADD COLUMN held_cents bigint NOT NULL DEFAULT 0 CHECK (held_cents >= 0),
  ADD COLUMN last_posting_seq bigint NOT NULL DEFAULT 0,
  ADD CONSTRAINT chk_available_nonneg CHECK (balance_cents - held_cents >= 0);

ALTER TABLE transactions
  ADD COLUMN status text NOT NULL DEFAULT 'POSTED'
      CHECK (status IN ('PENDING','POSTED','DECLINED','CANCELED')),
  ADD COLUMN direction text NOT NULL CHECK (direction IN ('CREDIT','DEBIT')),
  ADD COLUMN reference text NOT NULL,
  ADD COLUMN payment_method text NOT NULL,
  ADD COLUMN merchant_name text,
  ADD COLUMN merchant_raw_description text,
  ADD COLUMN merchant_category_code char(4),
  ADD COLUMN card_last4 char(4),
  ADD COLUMN category text NOT NULL DEFAULT 'OTHER',
  ADD COLUMN category_source text NOT NULL DEFAULT 'AUTO'
      CHECK (category_source IN ('AUTO','CUSTOMER')),
  ADD COLUMN authorized_at timestamptz,
  ADD COLUMN posted_at timestamptz,
  ADD COLUMN posting_seq bigint,
  ADD COLUMN balance_after_cents bigint,
  ADD COLUMN reverses_transaction_id uuid REFERENCES transactions (id),
  ADD COLUMN decline_reason text;

CREATE UNIQUE INDEX idx_transactions_reference ON transactions (reference);
CREATE UNIQUE INDEX idx_transactions_account_seq ON transactions (account_id, posting_seq);
CREATE UNIQUE INDEX idx_transactions_reverses ON transactions (reverses_transaction_id)
    WHERE reverses_transaction_id IS NOT NULL;   -- at most one reversal per original
-- Run only after the backfill below has populated all three posted fields.
ALTER TABLE transactions ADD CONSTRAINT chk_posted_fields CHECK (
    (status = 'POSTED') = (posting_seq IS NOT NULL AND balance_after_cents IS NOT NULL AND posted_at IS NOT NULL));
```

Columns shown `NOT NULL` without a default are added nullable, backfilled, then
constrained. The backfill runs in the same migration and transaction. Existing rows become
`POSTED`, with `posted_at = created_at`, `direction` taken from `type`,
`payment_method = 'ONLINE_BANKING'` (`INTERNAL_TRANSFER` for transfers), and
category from the type rules below. `posting_seq` is `row_number()` and
`balance_after_cents` is a running `sum()`, both ordered by
`(created_at, id)` per account. `accounts.last_posting_seq` becomes the maximum
`posting_seq`. The migration ends by asserting the invariant; if any account's
final `balance_after_cents` differs from `balance_cents`, it raises an exception
and rolls back.

### Types and direction

| Type | Direction | Created by | Payment method |
|---|---|---|---|
| `DEPOSIT` | CREDIT | public API | `ONLINE_BANKING` |
| `WITHDRAWAL` | DEBIT | public API | `ONLINE_BANKING` |
| `TRANSFER_IN` / `TRANSFER_OUT` | CREDIT / DEBIT | public API (transfer) | `INTERNAL_TRANSFER` |
| `CARD_PAYMENT` | DEBIT | **internal only**: card simulator (#111) | `CARD` |
| `INTEREST` | CREDIT | **internal only**: scheduled job | `SYSTEM` |
| `FEE` | DEBIT | **internal only**: scheduled job | `SYSTEM` |
| `REVERSAL` | opposite of original | **internal only**: dispute resolution (see Reversals) | `SYSTEM` |

No public endpoint accepts `type`, `status`, `INTEREST`, `FEE` or `REVERSAL`.
`amount_cents > 0` stays. The sign travels in `direction`, and the API exposes
both `amount` (magnitude) and `signedAmount`.

### Reference

The format is `BX-` + 10 Crockford base32 characters (50 random bits), for
example `BX-7K2M9QX4TD`. It is generated by the service and has a unique index.
On the rare collision, the insert is retried with a new value up to three times.
It is case-insensitive on search. Backfilled rows use the same random generator
and collision-retry policy as new rows, checking each reference against those
already assigned in the migration.

### Writing a posted row (C1)

Every booking, whether deposit, withdrawal, transfer leg, capture, interest,
fee or reversal, is **one database transaction** that runs one conditional
update and uses its result for the insert:

```sql
UPDATE accounts
SET balance_cents = balance_cents + :signed, last_posting_seq = last_posting_seq + 1
WHERE id = :account_id AND balance_cents - held_cents + :signed >= 0   -- debit guard (ADR-003)
RETURNING balance_cents, last_posting_seq;
-- then INSERT the POSTED row with balance_after_cents = returned balance, posting_seq = returned seq
```

Zero updated rows means the booking did not apply: check account existence and return
404 `ACCOUNT_NOT_FOUND` if absent, otherwise 422 `INSUFFICIENT_FUNDS` (ADR-003). The
row lock serialises postings per account, so `posting_seq` is gap-free and
`balance_after_cents` is exact without reading any other rows.

### Holds (card authorisations)

- **Authorise**: `UPDATE accounts SET held_cents = held_cents + :amt WHERE id = :id AND balance_cents - held_cents >= :amt`. One row means insert `PENDING` with `authorized_at`. Zero rows means insert `DECLINED` with `decline_reason = 'INSUFFICIENT_FUNDS'`, with no balance effect.
- **Capture** (in place): in one transaction, lock the account row and then the authorisation row (`SELECT ... FOR UPDATE`), and recheck that its status is `PENDING`; otherwise do nothing. Release the hold and post (`held_cents -= amt`, then the posting update above), then update the row to `POSTED` with `posted_at`, `posting_seq` and `balance_after_cents`. The captured amount equals the authorised amount in this demo.
- **Expire or release**: in one transaction, acquire the same locks in the same order and recheck `PENDING`; otherwise do nothing. Then decrement `held_cents` by the amount and change the row to `CANCELED`. Default expiry is 7 days (`CARD_HOLD_EXPIRY_DAYS`).
- Withdrawals, transfers and fees check **available** balance (`balance − held`), not ledger balance. This tightens SPEC §6 rule 2.

### Reversals (B1)

A reversal inserts a new `POSTED` row with `type = REVERSAL`, the opposite
direction, the same amount and `reverses_transaction_id = original.id`. It is
booked like any other posting. Only stored-`POSTED` originals of a type other
than `REVERSAL` can be reversed, and the partial unique index allows at most
one reversal each. Reversals are created only internally, when a dispute is
resolved `RESOLVED_REFUNDED`.

### Categories (fixed list, TX-07)

`GROCERIES`, `DINING`, `TRAVEL`, `TRANSPORT`, `UTILITIES`, `HOUSING`, `SHOPPING`,
`ENTERTAINMENT`, `HEALTH`, `EDUCATION`, `INCOME`, `TRANSFERS`, `CASH`,
`FEES_AND_INTEREST`, `OTHER`.

Automatic rules apply in order. `DEPOSIT` → `INCOME`. `TRANSFER_*` → `TRANSFERS`.
`WITHDRAWAL` → `CASH`. `INTEREST`/`FEE` → `FEES_AND_INTEREST`. `REVERSAL` takes
the original's category. `CARD_PAYMENT` maps by merchant category code through a
static MCC table, falling back to `OTHER`. `category_source` lets TX-08 (custom
categories and labels) record customer overrides. Keep `category` as the fixed
taxonomy; a future custom category is represented separately by an optional
`customCategory` object containing its customer-scoped UUID and display name.
When present, it is the transaction's effective category and `categorySource`
is `CUSTOMER`; otherwise `category` is effective. TX-08 may also assign a
predefined category with `categorySource = CUSTOMER` and no `customCategory`.
Custom categories and labels are customer-owned metadata, not ledger changes.
TX-08 will define their storage and management; the response and
`custom_category_id` filter are reserved now so custom categories can be
returned and searched without changing the existing enum.

### Simulated vs real

Real in the demo: ledger postings, balances, holds arithmetic, references, running balance.
Simulated: card authorisations and captures, merchant names, raw descriptions,
MCCs and `card_last4` (synthetic data; never a real PAN). Interest and fee
schedules are simulated too.

## Consequences

- Good: running balance is O(1) to read, exact, and ordered by `posting_seq`, never by page contents.
- Good: booked rows are immutable apart from a single `PENDING → POSTED` capture, which never changes the amount.
- Good: the invariant stays a simple sum over one status, which is cheap to assert in tests.
- Bad: `REVERSED` is derived, so filtering by it needs a join on `reverses_transaction_id` (indexed).
- Bad: A1 differs from the Retail profile's "separately identified posting". It is acceptable here because one row cannot be double-counted. A real ledger adapter would follow A2.
- Bad: tightening withdrawals to available balance can turn a previously allowed withdrawal into `INSUFFICIENT_FUNDS` while a hold is outstanding. This is intended.

## Pros and Cons of the Options

- **A1** Good: no double counting by construction; simple. Bad: the authorisation's identity becomes the posting's identity.
- **A2** Good: mirrors card networks and the Retail profile. Bad: needs a link table and de-duplication rules to keep holds and postings from being summed; more work than the demo needs.
- **B1** Good: immutability, audit trail, matches the Retail profile. Bad: the derived status costs a join.
- **B2** Good: trivial query. Bad: mutates booked history and breaks the posted-sum invariant and every earlier `balance_after_cents`.
- **C1** Good: exact, cheap, consistent under concurrency because the account row is locked. Bad: an extra column to maintain in every write path.
- **C2** Good: no extra column. Bad: cost grows with history size, and it is easy to compute from only the visible page, which the Retail profile forbids.
