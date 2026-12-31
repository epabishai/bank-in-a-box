CREATE TABLE customers (
    id uuid PRIMARY KEY,
    name text NOT NULL,
    email text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX idx_customers_email_lower ON customers (lower(email));

ALTER TABLE accounts ADD COLUMN customer_id uuid REFERENCES customers (id);

INSERT INTO customers (id, name, email, created_at)
SELECT gen_random_uuid(), name, email, created_at FROM accounts;

UPDATE accounts a SET customer_id = c.id
FROM customers c WHERE lower(c.email) = lower(a.email);

ALTER TABLE accounts ALTER COLUMN customer_id SET NOT NULL;
CREATE INDEX idx_accounts_customer ON accounts (customer_id);
DROP INDEX idx_accounts_email_lower;
