# ADR-009: Transaction exports and document generation

- Status: Accepted
- Date: 2026-12-21
- Issue: #105 (epic #103)

## Context and Problem Statement

TX-10 requires exporting the transaction history a customer is looking at as
CSV, Excel (XLSX) and PDF. Exports must use exactly the same filters as the
search API (ADR-008), never use floating-point money (ADR-002), resist
spreadsheet formula injection, and be bounded so that one request cannot
exhaust the JVM heap. The statement PDF (ADR-010, #106) reuses the PDF library
chosen here.

## Considered Options

| Format | Options |
|---|---|
| CSV | **Apache Commons CSV**, OpenCSV, hand-written writer |
| XLSX | **Apache POI (`poi-ooxml`, SXSSF)**, FastExcel (`org.dhatim:fastexcel`) |
| PDF | **Apache PDFBox**, OpenPDF, iText 7+ |

## Decision

### Libraries (current stable releases on Maven Central, checked 2026-12-21)

| Format | Artifact | Version | License |
|---|---|---|---|
| CSV | `org.apache.commons:commons-csv` | 1.14.1 | Apache-2.0 |
| XLSX | `org.apache.poi:poi-ooxml` | 6.0.1 | Apache-2.0 |
| PDF | `org.apache.pdfbox:pdfbox` | 3.0.8 | Apache-2.0 |

Rejected:
- **iText 7+** is AGPL or commercial, which is incompatible with a permissively licensed repository.
- **OpenPDF** is LGPL/MPL. It is acceptable but weaker than Apache-2.0, and its API is iText-4 era.
- **FastExcel** is smaller and faster, but POI is the de facto standard, and its streaming SXSSF writer is enough for the row cap.
- **OpenCSV** has no advantage over Commons CSV here.
- **Hand-written CSV** is easy to get wrong for quoting and newlines.

The backend agent re-checks these versions when adding the dependencies and
lets Dependabot keep them current.

### Endpoint

`GET /api/customers/{customerId}/transactions/export?format=csv|xlsx|pdf&<ADR-008 filters>`

- `page` and `limit` are ignored. The export covers **all** matching rows in the requested `sort`.
- Response headers: `Content-Type` (`text/csv; charset=UTF-8`,
  `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`,
  `application/pdf`), `Content-Disposition: attachment; filename="…"`,
  `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.

### Row cap and error

- `EXPORT_MAX_ROWS`, default **10,000**, applies to all formats.
- The service runs the ADR-008 `count(*)` first. If the count exceeds the cap,
  it returns **422 `EXPORT_TOO_LARGE`** as JSON **before** writing any file bytes.
  The message states the cap and the match count and suggests narrowing the
  filters. It contains no financial values.
- Missing or unknown `format` returns 400 `VALIDATION_ERROR`.

### Streaming vs buffering

| Format | Strategy |
|---|---|
| CSV | **Streamed** through a JAX-RS `StreamingOutput`; rows are read with a JDBI result iterator (fetch size 500) and written as they arrive. |
| XLSX | **Streamed** with POI `SXSSFWorkbook(100)`, which keeps 100 rows in memory and flushes the rest to a temp file; `workbook.dispose()` in `finally`. |
| PDF | Rendered before sending the response, with the additional limits below. A completed PDF is sent only after rendering succeeds, so a failure cannot produce a truncated 200 response. |

PDF memory is bounded by more than the row cap, because row count alone does
not limit text size. Free-text fields (`merchant`, `description`, `reference`,
`category`, account nickname) are truncated to **200 characters** with a
trailing `…` in the PDF only; CSV and XLSX keep the full value. This also
covers existing data longer than the limit, which is truncated at render time
and never rejected. The PDF is also capped at `EXPORT_PDF_MAX_PAGES`, default
**500**. If rendering would exceed that, the service aborts before writing any
response bytes and returns **422 `EXPORT_TOO_LARGE`** suggesting narrower
filters, the same as the row cap.

Once streaming has started, a database error cannot change the HTTP status. The
stream is aborted and the error logged, and the client sees a truncated
download. This is acceptable because the pre-count makes such failures rare.

### Columns (all formats, in this order)

`date` (ISO-8601 instant, UTC), `account` (nickname + masked number `••••1234`,
the last four characters of the account UUID's final group), `reference`,
`type`, `status`, `merchant`, `description` (raw merchant description or note),
`category`, `payment_method`, `amount` (signed), `currency` (`USD`),
`balance_after` (empty unless `POSTED`/`REVERSED`).

### Money in documents

- Amounts are rendered from `long` cents with `BigDecimal.valueOf(cents, 2).toPlainString()`, for example `-12.50`. **No `double` or `float` is used anywhere in the export path.**
- XLSX writes `amount` and `balance_after` as **text cells** with a right alignment style. POI's numeric cells are IEEE-754 doubles, which ADR-002 forbids. The trade-off: users must convert the column to sum it in Excel.
- PDF shows amounts in tabular figures with a leading `−` for debits, and adds a footer with total credits, total debits (positive magnitudes) and row count. Totals are summed in `long`.

### Formula and CSV injection

Every **free-text** field (`merchant`, `description`, `reference`, `category`,
account nickname) that starts with `=`, `+`, `-`, `@`, tab (`\t`) or carriage
return (`\r`) gets a single quote (`'`) prefix. This follows OWASP guidance.
CSV fields are then quoted by Commons CSV (`CSVFormat.RFC4180`, with quote mode
`ALL_NON_NULL`). XLSX cells are always string cells; no formula cell is ever
created. Generated numeric strings (`amount`, `balance_after`) are not
prefixed, because a leading `-` there is a sign, not user input, and they never
contain user text.

CSV is UTF-8 **with a BOM** so Excel detects the encoding, uses CRLF line
endings and has a header row.

### PDF specifics

The row cap alone does not bound PDF memory. Additionally:

- Each free-text value included in a PDF, including customer name, account
  nickname, merchant, description, reference, category and filter values, is
  limited to **4,096 UTF-8 bytes**; the complete rendered header text is
  limited to **16,384 UTF-8 bytes**. Enforce these limits for every PDF export,
  including existing data, without truncating or silently omitting content.
  Check database text lengths before fetching the values into the renderer,
  using the same repeatable-read snapshot for the checks and row iteration;
  check request-derived values and the aggregate header size before building
  the header.
- Limit the document to **500 pages** and **16 MiB** of encoded PDF data.
  Place at most **40 rows per page** and check the page limit before creating
  each page. Enforce the byte limit while writing to a bounded, file-backed
  output, not after buffering an unrestricted byte array.
- Iterate rows rather than collecting them, use PDFBox file-backed scratch
  storage, reuse the embedded font, and clean up temporary files on every
  exit path. Bound concurrent PDF renders to one per application instance.
- If any text, page or document limit is exceeded, discard the partial output
  and return **422 `EXPORT_TOO_LARGE`** before sending file bytes. The message
  identifies the limit and suggests narrowing the filters; it contains no
  field values or financial data. Oversized existing records are handled the
  same way; they are neither altered nor exported in truncated form. Other
  rendering failures return 500.

A4 landscape. An embedded open-licensed TTF font (Inter, SIL OFL 1.1) is bundled
on the classpath, because the standard-14 fonts cannot encode non-Latin-1
merchant names. Characters the font cannot encode are replaced with `?`. The
header shows customer name, filters applied, generation time, and the
disclaimer "Activity export, not an official statement." The PDF has a
document title and language set; tagged-PDF accessibility is a follow-up.

### File naming

`transactions-{yyyyMMdd'T'HHmmss'Z'}.{csv|xlsx|pdf}`, using the UTC generation
time. Customer names, emails and IDs are **not** included, so exported files do
not carry personal data in their names.

## Consequences

- Good: three Apache-2.0 libraries with active maintenance; PDFBox is reusable for statements (#106, #118).
- Good: identical filter semantics in screen and file; PDF resource limits bound each render.
- Bad: three new dependencies, plus POI's transitive set (commons-compress, xmlbeans, log4j-api), increase the shaded JAR size. The image must still meet the 250 MB target (SPEC §8).
- Bad: text-typed amounts in XLSX are less convenient. This is a deliberate correctness trade-off.
- Bad: PDFs exceeding the text, page or document limits must be narrowed, even when the row cap is not exceeded.
