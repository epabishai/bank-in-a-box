# Architecture Decision Records

This directory records the architectural decisions for Bank in a Box using the
[MADR format](https://adr.github.io/madr/). The product and technical baseline
is defined in [`specs/SPEC.md`](../../specs/SPEC.md).

| ADR | Decision |
|---|---|
| [ADR-001](001-stack.md) | Dropwizard, JDBI 3, PostgreSQL, and Flyway |
| [ADR-002](002-money.md) | Money as `long` cents, with `BigDecimal` at the API edge |
| [ADR-003](003-balance-concurrency.md) | Conditional updates for concurrent balance changes |
| [ADR-004](004-spa-serving.md) | Serve the SPA from Dropwizard with an `index.html` fallback |
| [ADR-005](005-agent-team.md) | Issue-to-agent-to-PR team workflow |
| [ADR-006](006-customers-and-ownership.md) | Customers own accounts; customer UUID is a bearer capability (no authn) |
| [ADR-007](007-transaction-lifecycle.md) | Transaction status, holds, references, and running balance written at posting |
| [ADR-008](008-search-and-filtering.md) | Search with `pg_trgm`, shared filters, `page`/`limit` paging |
| [ADR-009](009-exports.md) | CSV/XLSX/PDF exports with Commons CSV, POI and PDFBox |
| [ADR-010](010-statements.md) | Monthly statements as immutable hashed snapshots; reconciliation, retention, verification, delivery preference and in-app notifications |
