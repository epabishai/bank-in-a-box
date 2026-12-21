# ADR-008: Transaction search, filtering, sorting, and paging

- Status: Accepted
- Date: 2026-12-21
- Issue: #105 (epic #103)

## Context and Problem Statement

Customers must search (TX-05) and filter (TX-06) transaction history across all
of their accounts (TX-01), with predictable ordering and paging. The same query
semantics feed exports (ADR-009). The existing endpoint
`GET /api/accounts/{id}/transactions` pages with `page`/`limit` and returns
`total`. The Retail Banking profile requires opaque signed cursors in the long
run (`specs/SPEC.md` §12.7 invariant 5).

## Considered Options

**Text search**
- S1. **`ILIKE '%q%'` accelerated by `pg_trgm` GIN indexes**
- S2. PostgreSQL full-text search (`tsvector`)
- S3. External search engine (OpenSearch, Elasticsearch)

**Paging**
- P1. **Keep `page`/`limit` (offset) with a deterministic sort**
- P2. Keyset (cursor) paging now

## Decision

Chosen: **S1** and **P1**.

### Query parameters

These are shared by `GET /api/customers/{customerId}/transactions`,
`GET /api/accounts/{id}/transactions` (where `account_id` is not accepted) and
the export endpoint.

| Param | Type | Semantics |
|---|---|---|
| `q` | string, 1–100 chars after trim | Case-insensitive substring match on `merchant_name`, `merchant_raw_description`, `note` **or** `reference`. If `q` also parses as a money amount (`^\d+(\.\d{1,2})?$`), the filter adds **OR** `amount_cents = q × 100` (exact). LIKE wildcards in `q` (`%`, `_`, `\`) are escaped and matched literally. |
| `account_id` | UUID, repeatable | Restrict to these accounts. Each must belong to the customer, otherwise 404 `ACCOUNT_NOT_FOUND`. Omitted means all of the customer's accounts. |
| `from` | ISO-8601 instant with offset | **Inclusive** lower bound on `created_at` (`>=`). |
| `to` | ISO-8601 instant with offset | **Exclusive** upper bound on `created_at` (`<`). `from` must be earlier than `to`, otherwise 400. |
| `min_amount` / `max_amount` | money (≤ 2 decimals, > 0) | Inclusive bounds on the magnitude `amount_cents`. `min_amount ≤ max_amount`, otherwise 400. |
| `category` | enum, repeatable | ADR-007 category list. |
| `custom_category_id` | UUID, repeatable | Match custom category IDs on transactions in the authorized account scope (ADR-007; reserved for TX-08). Unknown or other customers' IDs match no rows. |
| `type` | enum, repeatable | ADR-007 types. |
| `status` | enum, repeatable | `PENDING`, `POSTED`, `DECLINED`, `CANCELED`, `REVERSED`. `POSTED` matches stored-posted rows that are **not** reversed; `REVERSED` matches reversed originals. |
| `sort` | enum | `date_desc` (default), `date_asc`, `amount_desc`, `amount_asc`. |
| `page` | int ≥ 1 | Default 1. |
| `limit` | int 1–100 | Default 20. |

Different parameters combine with **AND**. Repeated values of one parameter
combine with **OR**. Unknown enum values, malformed instants, and more than
2 decimals return 400 `VALIDATION_ERROR`.

`created_at` is the transaction date the customer sees: the authorisation time
for card payments and the booking time for everything else. Every sort has the
tie-breaker `id` in the same direction, so pages are deterministic.

### Paging (P1) and its justification

Keep `page`/`limit`/`total`. This is the existing contract (SPEC §5), the
explorer UI needs "page N of M", and exports need the exact `total` to enforce
the row cap before streaming. The known drawback is drift: a new transaction can
shift items between pages. That is acceptable for a single-user demo. Moving to
signed keyset cursors bound to principal, account, filters, watermark and expiry
is a requirement of the Retail profile and needs a superseding ADR together with
authentication. Pages beyond the last return `items: []` with the correct `total`.

### Indexes

```sql
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX idx_tx_account_created ON transactions (account_id, created_at DESC, id DESC);  -- replaces V1 index
CREATE INDEX idx_tx_account_amount  ON transactions (account_id, amount_cents);
CREATE INDEX idx_tx_merchant_trgm   ON transactions USING gin (lower(merchant_name) gin_trgm_ops);
CREATE INDEX idx_tx_raw_desc_trgm   ON transactions USING gin (lower(merchant_raw_description) gin_trgm_ops);
CREATE INDEX idx_tx_note_trgm       ON transactions USING gin (lower(note) gin_trgm_ops);
-- reference: existing unique btree (ADR-007); search uses upper(reference) LIKE with the trigram index below
CREATE INDEX idx_tx_reference_trgm  ON transactions USING gin (upper(reference) gin_trgm_ops);
```

`pg_trgm` ships with `postgres:16-alpine` (contrib) and is a trusted extension,
so the application role can create it if it owns the database. If not, the
migration documents the one-line `CREATE EXTENSION` an administrator must run
first. Status, type and category filters are applied as predicates after the
account and date index scan. Their cardinality is too low for dedicated
indexes to pay off at this scale.

### Performance target

Seeded dataset: 1,000 customers × 3 accounts × 300 transactions (**900,000 rows**)
with realistic merchant names. Target: **p95 ≤ 250 ms server time** for a
customer-scoped search with `q` plus two filters at `limit=20`, measured by an
integration benchmark that runs 200 sequential requests on a warm database.
`total` is computed with `count(*)` over the same predicate. It is counted
within the target.

## Consequences

- Good: one query builder serves the customer endpoint, the account endpoint and exports. Behaviour stays identical.
- Good: no new infrastructure; trigram indexes make short substring searches fast.
- Bad: trigram indexes do not help queries shorter than 3 characters. Those fall back to a scan restricted by the account and date index, which is acceptable per customer.
- Bad: offset paging drifts and gets slower on deep pages. It is capped by `limit` ≤ 100 and by the typical per-customer history size.

## Pros and Cons of the Options

- **S1** Good: substring semantics match how people search ("amaz" finds "Amazon"), and references and partial notes work. Bad: write amplification from four GIN indexes.
- **S2** Good: stemming and ranking. Bad: word-based. Partial merchant names and references do not match, and ranking is not wanted (results sort by date).
- **S3** Good: scales and offers fuzzy search. Bad: a new service to run, secure and keep consistent with the ledger. Rejected for a single-container demo.
- **P1** Good: existing contract; gives page counts. Bad: drift and deep-offset cost.
- **P2** Good: stable and fast. Bad: breaks the existing contract and the UI's page numbers. Deferred to the Retail profile work.
