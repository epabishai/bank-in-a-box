# ADR-006: Customers and account ownership

- Status: Accepted
- Date: 2026-12-21
- Issue: #105 (epic #103)

## Context and Problem Statement

Transaction history must work **across all of a customer's accounts** (TX-01),
but the model has no customer. Today each `accounts` row carries its own `name`
and `email`, and `lower(email)` is unique across accounts, so one person can only
ever hold one account. We need a `Customer`, a way to give a customer several
accounts, a migration for existing data, and a stated access model.

The demo has no authentication. Account UUIDs already act as unguessable
capabilities: anyone who knows one can read and move money on that account.
The Retail Banking profile (`specs/SPEC.md` §12) requires the opposite: access
must derive from an authenticated subject plus active entitlements, never from
a client-supplied identifier. This ADR covers the demo only.

## Considered Options

1. **`customers` table, `accounts.customer_id` NOT NULL, email moves to the customer**
2. Group accounts by email on read (no new table)
3. Many-to-many `account_holders` (joint ownership) now

## Decision

Chosen option: **1**.

### Schema

```sql
CREATE TABLE customers (
    id uuid PRIMARY KEY,
    name text NOT NULL,
    email text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX idx_customers_email_lower ON customers (lower(email));

ALTER TABLE accounts ADD COLUMN customer_id uuid REFERENCES customers (id);
-- backfill (below), then:
ALTER TABLE accounts ALTER COLUMN customer_id SET NOT NULL;
CREATE INDEX idx_accounts_customer ON accounts (customer_id);
DROP INDEX idx_accounts_email_lower;
```

`accounts.name` becomes the account nickname (for example "Everyday", "Savings").
`accounts.email` is kept for one release to avoid breaking readers, is no longer
unique, and is always written equal to the owning customer's email. A later
migration drops it.

### Migration and backfill (one Flyway migration, one transaction)

Because `lower(accounts.email)` is unique today, there is exactly one account
per distinct email, so the backfill is one customer per existing account:

```sql
INSERT INTO customers (id, name, email, created_at)
SELECT gen_random_uuid(), a.name, a.email, a.created_at FROM accounts a;
UPDATE accounts a SET customer_id = c.id
FROM customers c WHERE lower(c.email) = lower(a.email);
```

`gen_random_uuid()` is built into PostgreSQL 13+, so no extension is needed.
The migration must succeed on an empty database and on a database with data. An
integration test runs it against seeded V1 data and asserts every account has a
customer.

### API behaviour

- `POST /api/customers` creates a customer (`name`, `email`). Duplicate email → 409 `EMAIL_ALREADY_EXISTS`.
- `POST /api/customers/{customerId}/accounts` opens another account (`name`, `initial_deposit?`).
- `POST /api/accounts` stays backward compatible: it creates a **new customer**
  and their first account in one database transaction. A duplicate email still
  returns 409 `EMAIL_ALREADY_EXISTS`.
- `Account` representations do not include `customerId`. The `POST /api/accounts` creation response returns it separately so the caller can use customer-scoped endpoints without deriving the capability from an account UUID. Account representations still include `email`, the customer's email, for backward compatibility.

### Access model (demo)

- **The customer UUID is a bearer capability**, like account UUIDs today: anyone
  who knows it can read every account, transaction, export and dispute for that
  customer, and open disputes. UUIDs are random (v4) and never enumerable through
  the API. Account-scoped reads never reveal the customer UUID.
- Every customer-scoped request checks ownership. A resource that exists but
  belongs to another customer returns the **same 404** as a missing one
  (`ACCOUNT_NOT_FOUND`, `TRANSACTION_NOT_FOUND`, `DISPUTE_NOT_FOUND`), so the API
  does not reveal that another customer's resource exists.
- **Real authentication and authorization are out of scope** for this demo. The
  Retail Banking profile's entitlement model (primary, joint, delegate, service
  identities) is not implemented; it needs its own ADR before any non-demo use.

## Consequences

- Good: one customer can hold many accounts, and history can span them with one index lookup (`idx_accounts_customer`).
- Good: existing clients of `POST /api/accounts` keep working.
- Bad: duplicated `accounts.email` for one release; it must be kept in sync until dropped.
- Bad: the capability model is unsafe for real money. It is acceptable only because this is a demo with synthetic data.

## Pros and Cons of the Options

### 1. `customers` table (chosen)
- Good: explicit ownership, a cheap foreign key, and a clean path to entitlements later.
- Bad: needs a data migration.

### 2. Group by email on read
- Good: no migration.
- Bad: email uniqueness across accounts forbids more than one account per person, so it does not satisfy TX-01. Changing an email would also silently reassign ownership.

### 3. Many-to-many holders now
- Good: models joint accounts.
- Bad: joint and delegate entitlements are an open bank-policy decision (Retail profile §12.8). Building them now is speculative. Option 1 can grow into this by adding an `account_entitlements` table without changing `customer_id` semantics for the primary holder.
