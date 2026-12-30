# Statements, reconciliation and delivery

Design for issue #108. Sources: [SPEC §7 and §13](../../specs/SPEC.md#13-statements), [ADR-002](../adr/002-money.md), [ADR-010](../adr/010-statements.md), and the [OpenAPI contract](../../specs/openapi.yaml). Shared interaction rules and tokens are in [components.md](components.md) and [tokens.md](tokens.md). This is a design specification, not React code.

**Scope conflict:** the issue requests delivery preferences per account, but SPEC §13.6 and ADR-010 D9 explicitly choose one preference per customer and reject per-account settings. The design below follows those sources: one setting applies to all of the customer's accounts. A per-account setting requires a spec/ADR decision, not a misleading control.

## 1. Navigation and layouts

Desktop is ≥1024px; mobile is 375px. Between them retain the single-column order until there is room for usable columns. Use 24px card padding on desktop and 16px on mobile. Header navigation links to Statements and Statement delivery; Reports and Notifications have reserved entry points. The history list and detail are separate routes. All values below are illustrative.

```text
DESKTOP — history
+--------------------------------------------------------------------------------+
| Bank in a Box    Overview  Transactions  Statements       Notifications (2)  |
| Statements                                           [Reports] [Delivery]      |
| Account [All accounts v]  Period type [All v]  Year [All v]                    |
| Online history starts [retentionStartMonth]                                     |
| Period          Account       Opening   Credits   Debits   Closing   Issued    |
| Monthly 2026-11 Everyday ••••d17a  ...       ...       ...      ...  Dec 1     |
| [View] [Preview PDF] [Download PDF] [All accounts]                              |
| More rows, newest first                                                         |
+--------------------------------------------------------------------------------+

MOBILE — history
+--------------------------------+
| Bank in a Box  Notifications 2 |
| Statements                     |
| [Reports] [Delivery]           |
| Account [All accounts       v] |
| Period type [All            v] |
| Year [All                   v] |
| Online history starts [month]  |
| Monthly 2026-11                |
| Everyday ••••d17a              |
| Opening / Credits              |
| Debits / Closing               |
| Issued Dec 1                   |
| [View] [Preview PDF]           |
| [Download PDF] [All accounts]  |
| More statement cards           |
+--------------------------------+
```

- History `/customers/:customerId/statements`: account and period type are multi-select filters (empty means all); year is optional. Period types are Monthly, Quarterly and Annual. List newest first as returned by the API; no pagination. Year matches the year in which the period ends. Each row or mobile card shows period type and period, nickname and masked account, opening, credits, debits, closing and issue date. Actions have accessible names including period and account; “All accounts” opens the consolidated view for that period.
- View opens `/customers/:customerId/statements/:statementId`. Preview PDF opens the inline PDF in a **new tab**, as SPEC §13.7 requires; Download PDF requests the attachment. Both remain available from the detail page. Announce the new tab in the Preview PDF link's accessible name.
- Display business date ranges with an inclusive last day derived from the exclusive `periodEnd`, and name the statement's bank timezone. Show the actual start for a partial first quarter/year. Issue time is labeled separately. Format USD using JetBrains Mono tabular numerals, two decimal places, and exact integer-cent handling per ADR-002; never recompute a statement's balances from visible lines or use floating-point arithmetic.

```text
DESKTOP — detail
+--------------------------------------------------------------------------------+
| [Back to statements]  Monthly statement 2026-11       [Preview PDF] [Download] |
| Everyday ••••d17a  | period dates and bank timezone | issued | revision       |
| +----------------------------------+ +---------------------------------------+ |
| | Reconciliation (HTML text)       | | PDF preview (optional embedded panel)  | |
| | Opening ...  Deposits ...        | | [Open PDF in new tab] [Download PDF]  | |
| | Interest ... Credit adjustments  | | If unavailable: use HTML or download | |
| | Credits ... Withdrawals ...      | +---------------------------------------+ |
| | Fees ... Debit adjustments ...   |                                           |
| | Debits ... Closing ...           |                                           |
| +----------------------------------+                                           |
| Pending transactions are not included.                                        |
| Statement lines: date | description | reference | debit | credit | balance     |
| Verification code / SHA-256 / disclosure                                       |
+--------------------------------------------------------------------------------+

MOBILE — detail
+--------------------------------+
| [Back] Monthly statement       |
| Account, dates, zone, revision |
| [Preview PDF] [Download PDF]   |
| Reconciliation (HTML text)     |
| Opening ... Closing ...        |
| Pending transactions excluded  |
| PDF panel or fallback          |
| Statement lines (stacked)      |
| Verification code / SHA-256    |
+--------------------------------+
```

Detail header shows the as-issued customer name, account nickname and masked number, period type and key, inclusive display dates, timezone, issue date and revision. The HTML lines retain statement order and show posting date, transaction date, description, reference, debit or credit and running balance; label reversed lines “Reversed”. Mobile lines are labeled stacked records, not an inaccessible clipped table. Show “Pending transactions are not included”; do not show available balance.

### Reconciliation card

The HTML card is always present independently of the PDF. In reading order show opening balance; deposits, interest, credit adjustments and total credits with count; withdrawals, fees, debit adjustments and total debits with count; closing balance; then the explicit equation **Opening + total credits − total debits = closing**. Credits and debits and their breakdown are positive magnitudes. Labels explain deposits include incoming transfers, and withdrawals include outgoing transfers and card payments. Use the server's as-issued figures; zeros are real returned values, never placeholders for failed requests. The card and line data are selectable, semantic HTML text with headings and table headers or labeled records.

### PDF and accessible alternative

The optional embedded panel uses the inline PDF response and a descriptive frame title; it supplements, never replaces, the complete HTML detail and reconciliation card. Keep “Open PDF in new tab” and “Download PDF” outside the frame, keyboard reachable even if a browser plugin fails or embed support cannot be detected. If loading fails or embedding is unavailable, show “PDF preview unavailable in this browser. Read the statement above, open the PDF in a new tab, or download it.” Do not claim that a loaded frame proves the PDF is accessible. If the official PDF is inaccessible, direct the user to bank support; HTML provides the accessible preview. PDF requests use the documented inline or attachment dispositions and no-store handling; never invent public document URLs.

Show the full verification code and SHA-256 as selectable text, with “Anyone with this code can see this statement's totals.” Link to public verification only as an explicit user action; do not expose the code in notification text.

## 2. Statement delivery

`/customers/:customerId/settings/statements` shows one customer-wide setting, including the current value and effective date when returned. Default is Paper. Explain: “This setting applies to all your accounts. Paper delivery is simulated; nothing is mailed. Statements remain available online.”

```text
DESKTOP — delivery                      MOBILE — delivery
+------------------------------------+  +-------------------------------+
| Statement delivery                 |  | Statement delivery            |
| Current: Paper (all accounts)      |  | Current: Paper (all accounts) |
| (o) Paper  ( ) Electronic          |  | (o) Paper                     |
| Current disclosure [server text]   |  | ( ) Electronic                |
| [ ] I consent to electronic       |  | Current disclosure            |
|     statement delivery             |  | [server text and version]     |
| [Review change]                    |  | [ ] I consent ...             |
| Change history: date | setting |   |  | [Review change]               |
| consent version                    |  | Change history (stacked)      |
+------------------------------------+  +-------------------------------+
```

- Render the current disclosure **text and version returned by the server**, not a hard-coded or paraphrased substitute. Selecting Electronic reveals an unchecked, labeled consent checkbox tied to that disclosure. Review is blocked until checked; field error explains what is needed.
- Review displays the requested choice, customer-wide scope, disclosure and version, and consent acknowledgement for Electronic. Provide Confirm change and Back; no write occurs on review. Confirm sends `delivery`, `consent: true` and the displayed `disclosureVersion` for Electronic. For Paper, explain that confirmation withdraws electronic consent; send Paper without consent fields. Disable duplicate confirmation while saving.
- Only after a successful response show “Statement delivery updated” with the returned setting and `effectiveFrom`; statements issued after that time use it. If the selection is unchanged, say “No change to save” and do not imply a new history entry. On failure retain the selection; if disclosure is stale, reload it and require fresh consent and review. A failed or uncertain save must not be presented as successful: reload the current setting before another attempt.
- Change history is newest first, showing date, setting and consent version when present; use “Not applicable” where absent. With no entries show “No delivery changes yet”; do not invent a default change date.

## 3. Should-have hooks

These are separate routes/slots, not alternatives that change official statements:

| Surface | Entry and content | Important behavior |
|---|---|---|
| Custom-range activity | Reports `/customers/:customerId/reports`, Custom range tab: account multi-select, From and To dates, submit, figures and lines, PDF actions | Label “Activity report — not an official statement”; no verification code or hash. Dates are `[from, to)` in the bank timezone; label To “exclusive”, require `from < to`, ≤366 days, and `to` no later than today's bank business date. 422 tells the user to shorten the range. |
| Consolidated | History row “All accounts” → `/customers/:customerId/consolidated-statements/:period` | Show every eligible account section and its verification code, totals, PDF actions, and “Totals include transfers between your accounts.” No consolidated verification code. Missing constituent statement: “Not available yet”, not partial totals. |
| Annual summary | Reports, Annual summary tab: account multi-select and completed-year selector; per-account and total figures including interest and fees, monthly table, PDF actions | Label “Annual summary — not a tax document”; non-official, no lines, distinct from an official annual statement. Missing months: “Not available yet”, not partial totals. |
| Notifications | Header bell with text unread count; feed of up to 50 newest notifications | Fetch on navigation and every 60 seconds while visible. Show account nickname/masked number and period, never amounts; opening an item marks it read and links to the statement. In-app only; no email, SMS or push promise. |
| Public verification | `/verify` and `/verify/:code`: labeled code input and Verify button | Uppercase input; validate `SV-` plus 16 Crockford base32 characters. On valid response show status, period and dates, timezone, revision, issue date, masked account, currency, figures, line count and SHA-256 with “Compare these with your document.” Never show customer/account IDs, names, email, nickname or lines. Unknown and outside-retention codes have distinct messages. |

## 4. State and interaction contract

Common to all surfaces: native labeled controls, keyboard operation and logical visual/DOM order. Links underline on hover; interactive outlines strengthen without moving content. A 2px `accent` focus ring with 2px offset is visible on each control. Focus moves to the heading on route change, to the review heading when entering review, and returns to the triggering control on Back/Cancel. Errors are associated with fields and focus the first invalid field on submission. Announce loading, completion and errors once in an appropriate live region; do not put amounts in error banners. Keep filters and entered values on recoverable errors.

| Surface | Default / hover / focus | Loading / pending | Empty / outside retention | Error |
|---|---|---|---|---|
| History and filters | All accounts, types and years; use shared hover/focus rules. Show `retentionStartMonth` from the response. | Announce “Loading statements”; static row placeholders; retain prior results marked “Updating” on filter refresh. | No statements: “Statements appear shortly after month end. Online history starts [month].” No matches: “No statements match these filters” and Clear filters. The list omits older items; for a direct 410 show “Outside the online retention period. Contact the bank.” | Retain filters and offer Retry. A closed-period 404 says “Not available yet”; do not disclose ownership details. |
| Detail, summary and PDF | Accessible HTML is the primary reading order; controls use shared hover/focus rules. | Announce “Loading statement”; placeholders have no invented figures. PDF panel announces “Loading PDF”; keep HTML usable. Download/preview requests announce progress without duplicate activation. | A valid statement with no lines says “No posted transactions in this period” while showing returned figures. A 410 replaces content with the contact-bank message; do not show cached figures as current. | 404: “Statement not available yet” for a closed period. PDF failure uses the fallback in §1; 422 says “PDF is too large to generate” and preserves HTML. Other failures offer Retry; integrity failures never display partial or fabricated data. |
| Delivery and review | Show current setting and disclosure; controls use shared hover/focus rules. | “Loading delivery preferences”; while saving show “Saving…” and prevent duplicate writes. | No history: “No delivery changes yet.” Retention does not apply to preferences. | Field errors are inline; request failure preserves choices and offers Retry/reload as above. No success until confirmed by the server. |
| Reports and consolidated | Filters and actions follow shared rules; state which output is non-official where applicable. | Announce “Loading report” or “Loading consolidated statement”; no invented values. | Empty custom report lines: “No posted transactions in this range” with returned figures. Missing annual/consolidated data: “Not available yet.” A 410 says “Outside the online retention period. Contact the bank.” | Invalid dates/year identify the field; 422 instructs “Shorten the range” for activity reports, or “PDF is too large to generate” for PDF limits. Preserve selections and offer Retry. |
| Notification feed | Bell gives unread count in text and accessible name; feed links use shared hover/focus rules. | Announce “Loading notifications”; retain existing feed while refreshing. Opening begins mark-read without pretending it succeeded. | “No notifications yet.” A linked statement's 410 uses the contact-bank message. | “Notifications unavailable. Retry.” Preserve last known feed/count if refresh fails and label them out of date; a failed mark-read remains unread and can be retried. |
| Public verification | Empty labeled input; no automatic submission. Controls use shared hover/focus rules. | “Checking code…”; prevent duplicate submits. | Empty input prompts for a code. 410: “This statement is outside the online retention period. Contact the bank.” | Malformed code: “Enter a valid verification code.” Unknown code: “Code not found.” Other errors: “Verification unavailable. Retry.” Never show previous results as the result of a failed new request. |

## 5. Visual and accessibility audit

Use only SPEC §7 palette and type: Inter 400/500 for UI, 700 for headings; JetBrains Mono for IDs and amounts. Derived state tokens are aliases of existing colors, not new palette colors: `control-outline` = muted `#8B8FA8`; `hover-bg` = background `#0F1117` on surface; `focus-ring` = accent `#4F8EF7`; `disabled-fg` = muted on surface; `skeleton` = border `#2A2D3E` (decorative only). Hover adds underline or outline; disabled controls retain a visible label and semantic disabled state. Text never appears on skeletons or border.

WCAG relative-luminance ratios below are from the approved [token audit](tokens.md#contrast-audit); every text pair used here meets AA normal-text 4.5:1. The PDF itself is browser-rendered and is not assumed to meet this audit; the HTML alternative does.

| Foreground | Background `#0F1117` | Surface `#1A1D27` | Use |
|---|---:|---:|---|
| Text `#E8EAF0` | 15.69:1 | 13.98:1 | headings, body, figures |
| Muted `#8B8FA8` | 5.92:1 | 5.28:1 | dates, hints, disabled labels |
| Accent `#4F8EF7` | 5.88:1 | 5.24:1 | links |
| Danger `#F87171` | 6.82:1 | 6.08:1 | error text |
| Background `#0F1117` on accent `#4F8EF7` | 5.88:1 | — | primary button text |

Control outline muted on surface/background is 5.28:1 / 5.92:1; focus accent is 5.24:1 / 5.88:1, above the 3:1 non-text target. Border on surface is only 1.24:1, so it is never the sole boundary of an interactive control. Don't convey state by color alone. Use static loading placeholders and status text. Any optional transition follows the existing motion tokens; under `prefers-reduced-motion: reduce`, remove transitions and animation entirely and retain static focus, hover and pending cues.
