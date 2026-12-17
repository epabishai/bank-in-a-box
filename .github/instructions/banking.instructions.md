---
applyTo: "**/*.java,pom.xml"
---

- Use Money backed by long cents for monetary calculations; confine BigDecimal to parsing and formatting at the API boundary, per ADR-002.
- Reject amounts with more than two decimal places or outside the long cents range; never round or truncate.
- Keep Flyway modules on consistent versions.
- Require regression tests for changes to transaction behavior.
- Explain the business impact of identified issues.
